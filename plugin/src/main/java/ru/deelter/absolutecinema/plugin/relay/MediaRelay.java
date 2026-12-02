package ru.deelter.absolutecinema.plugin.relay;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import ru.deelter.absolutecinema.plugin.tools.Downloader;
import ru.deelter.absolutecinema.sync.NativeBundle;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The HTTP server players fetch media and FFmpeg from. Read-only, two folders, names restricted to a pattern,
 * byte ranges for seeking. FFmpeg archives are only served once they hash to the pinned digest.
 */
public final class MediaRelay implements AutoCloseable {

	private static final Pattern ROUTE = Pattern.compile(
			"/(media/[a-z0-9-]{1,100}\\.(?:mp4|m4a|mp3|ogg|webm|jpg|png)|natives/[a-z0-9-]{1,40}\\.(?:zip|tar\\.xz|bin)"
					+ "|live/[a-z0-9-]{1,40}/(?:index\\.m3u8|seg-\\d{6,8}\\.ts))");
	private static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");
	private static final Map<String, String> TYPES = Map.ofEntries(
			Map.entry("mp4", "video/mp4"), Map.entry("webm", "video/webm"), Map.entry("m4a", "audio/mp4"),
			Map.entry("mp3", "audio/mpeg"), Map.entry("ogg", "audio/ogg"), Map.entry("jpg", "image/jpeg"),
			Map.entry("png", "image/png"), Map.entry("zip", "application/zip"), Map.entry("xz", "application/x-xz"),
			Map.entry("bin", "application/octet-stream"), Map.entry("m3u8", "application/vnd.apple.mpegurl"),
			Map.entry("ts", "video/mp2t"));

	private final HttpServer server;
	private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
	private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor(
			Thread.ofPlatform().daemon().name("cinema-http-deadline").factory());
	private final Semaphore slots;
	private final Path root;
	private final Map<Path, FileTime> verifiedNatives = new ConcurrentHashMap<>();
	private final Map<java.net.InetAddress, java.util.concurrent.atomic.AtomicInteger> perAddress = new ConcurrentHashMap<>();
	/** Who may download at all; by default only addresses of players online. */
	private volatile java.util.function.Predicate<java.net.InetAddress> allowed = address -> true;
	private volatile int perAddressLimit = 4;
	/** A player's relay token, sent by the mod in {@link #TOKEN_HEADER}: lets them in whatever address they come from. */
	private volatile java.util.function.Predicate<String> validToken = token -> false;
	public static final String TOKEN_HEADER = "X-Cinema-Token";

	/**
	 * Accept the players' tokens besides their addresses: a player whose game and HTTP connections leave through
	 * different addresses (a VPN for one, a provider with many public addresses) is otherwise refused.
	 */
	public void acceptTokens(java.util.function.Predicate<String> validToken) {
		this.validToken = validToken;
	}

	public MediaRelay(Path root, String bindHost, int port, int maxConnections) throws IOException {
		this.root = root.toAbsolutePath().normalize();
		Files.createDirectories(this.root.resolve("media"));
		Files.createDirectories(this.root.resolve("natives"));
		this.slots = new Semaphore(Math.max(1, maxConnections));
		server = HttpServer.create(new InetSocketAddress(bindHost, port), 64);
		server.createContext("/", this::serve);
		server.setExecutor(workers);
		server.start();
	}

	public MediaRelay(Path root, int port) throws IOException {
		this(root, "127.0.0.1", port, 64);
	}

	public void restrict(java.util.function.Predicate<java.net.InetAddress> allowed, int perAddressLimit,
	                     int maxMbpsPerConnection) {
		this.allowed = allowed;
		this.perAddressLimit = Math.max(1, perAddressLimit);
		this.bytesPerSecond = maxMbpsPerConnection <= 0 ? 0 : maxMbpsPerConnection * 125_000L;
	}

	/** Highest speed of one connection, 0 for none. */
	private volatile long bytesPerSecond;

	public int port() {
		return server.getAddress().getPort();
	}

	public Path root() {
		return root;
	}

	private void serve(HttpExchange exchange) throws IOException {
		try (exchange) {
			java.net.InetAddress address = exchange.getRemoteAddress().getAddress();
			String token = exchange.getRequestHeaders().getFirst(TOKEN_HEADER);
			boolean tokenOk = token != null && !token.isBlank() && validToken.test(token.strip());
			if (address == null || !tokenOk && !allowed.test(address)) {
				exchange.sendResponseHeaders(403, -1);
				return;
			}
			// one address can't take every connection: a few each, the rest wait
			var count = perAddress.computeIfAbsent(address, ignored -> new java.util.concurrent.atomic.AtomicInteger());
			if (count.incrementAndGet() > perAddressLimit) {
				count.decrementAndGet();
				exchange.getResponseHeaders().set("Retry-After", "2");
				exchange.sendResponseHeaders(503, -1);
				return;
			}
			try {
				serveSlot(exchange);
			} finally {
				if (count.decrementAndGet() <= 0) {
					perAddress.remove(address, count);
				}
			}
		}
	}

	private void serveSlot(HttpExchange exchange) throws IOException {
		{
			if (!slots.tryAcquire()) {
				exchange.getResponseHeaders().set("Retry-After", "2");
				exchange.sendResponseHeaders(503, -1);
				return;
			}
			ScheduledFuture<?> deadline = deadlines.schedule(exchange::close, 30, TimeUnit.MINUTES);
			try {
				respond(exchange);
			} finally {
				deadline.cancel(false);
				slots.release();
			}
		}
	}

	private void respond(HttpExchange exchange) throws IOException {
		String method = exchange.getRequestMethod();
		boolean head = method.equals("HEAD");
		if (!head && !method.equals("GET")) {
			exchange.getResponseHeaders().set("Allow", "GET, HEAD");
			exchange.sendResponseHeaders(405, -1);
			return;
		}
		Matcher route = ROUTE.matcher(exchange.getRequestURI().getRawPath());
		if (!route.matches()) {
			exchange.sendResponseHeaders(404, -1);
			return;
		}
		Path file = root.resolve(route.group(1)).normalize();
		if (!file.startsWith(root) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
				|| !file.toRealPath().startsWith(root.toRealPath())) {
			exchange.sendResponseHeaders(404, -1);
			return;
		}
		if (route.group(1).startsWith("natives/") && !verifiedNative(file)) {
			exchange.sendResponseHeaders(404, -1);
			return;
		}
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
			long size = channel.size();
			long start = 0;
			long end = size - 1;
			Headers headers = exchange.getResponseHeaders();
			headers.set("Accept-Ranges", "bytes");
			headers.set("X-Content-Type-Options", "nosniff");
			// a live playlist changes every two seconds
			headers.set("Cache-Control", file.toString().endsWith(".m3u8") ? "no-cache" : "public, max-age=86400");
			String range = exchange.getRequestHeaders().getFirst("Range");
			if (range != null) {
				Matcher match = RANGE.matcher(range.strip());
				boolean valid = match.matches() && !(match.group(1).isEmpty() && match.group(2).isEmpty());
				if (valid) {
					try {
						if (match.group(1).isEmpty()) {
							start = Math.max(0, size - Long.parseLong(match.group(2)));
						} else {
							start = Long.parseLong(match.group(1));
							if (!match.group(2).isEmpty()) {
								end = Math.min(end, Long.parseLong(match.group(2)));
							}
						}
					} catch (NumberFormatException e) {
						valid = false;
					}
				}
				if (!valid || start > end || start >= size) {
					headers.set("Content-Range", "bytes */" + size);
					exchange.sendResponseHeaders(416, -1);
					return;
				}
				headers.set("Content-Range", "bytes " + start + "-" + end + "/" + size);
			}
			long length = size == 0 ? 0 : end - start + 1;
			String name = file.getFileName().toString();
			headers.set("Content-Type", TYPES.getOrDefault(name.substring(name.lastIndexOf('.') + 1),
					"application/octet-stream"));
			headers.set("Content-Length", Long.toString(length));
			exchange.sendResponseHeaders(range == null ? 200 : 206, head || length == 0 ? -1 : length);
			if (head || length == 0) {
				return;
			}
			channel.position(start);
			ByteBuffer buffer = ByteBuffer.allocate(1 << 16);
			OutputStream out = exchange.getResponseBody();
			long rate = bytesPerSecond;
			long started = System.nanoTime();
			long sent = 0;
			while (length > 0) {
				buffer.clear().limit((int) Math.min(length, buffer.capacity()));
				int read = channel.read(buffer);
				if (read < 0) {
					break;
				}
				out.write(buffer.array(), 0, read);
				length -= read;
				sent += read;
				if (rate > 0) {
					// paced: one download can't fill the server's line and lag the game for everyone
					long wait = started + sent * 1_000_000_000L / rate - System.nanoTime();
					if (wait > 0) {
						try {
							Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L));
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
							return;
						}
					}
				}
			}
		}
	}

	/** Hashes an archive once per change of the file, and serves it only with the pinned digest. */
	private boolean verifiedNative(Path file) throws IOException {
		NativeBundle bundle = NativeBundle.forArchive(file.getFileName().toString());
		if (bundle == null) {
			return false;
		}
		FileTime modified = Files.getLastModifiedTime(file);
		if (modified.equals(verifiedNatives.get(file))) {
			return true;
		}
		if (Downloader.sha256(file).equalsIgnoreCase(bundle.sha256())) {
			verifiedNatives.put(file, modified);
			return true;
		}
		verifiedNatives.remove(file);
		return false;
	}

	@Override
	public void close() {
		server.stop(0);
		workers.shutdownNow();
		deadlines.shutdownNow();
	}
}
