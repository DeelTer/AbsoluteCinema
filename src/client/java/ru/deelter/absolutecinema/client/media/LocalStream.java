package ru.deelter.absolutecinema.client.media;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.client.Debug;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A tiny HTTP server on the loopback address that gives FFmpeg a file while it is still being downloaded.
 * <p>
 * What is downloaded already is served from disk; for what is not, the answer waits until it arrives. Only a seek
 * far beyond the downloaded part is fetched from the relay directly, for that range, so a jump to the end doesn't
 * wait for the whole file. Nothing outside this machine can connect: it listens on 127.0.0.1 only.
 */
final class LocalStream {

	private static final Pattern RANGE = Pattern.compile("bytes=(\\d+)-(\\d*)");
	private static final Pattern PATH = Pattern.compile("/s/([0-9a-f]{24})");
	/** Further ahead than this (about 40 s of a capped video) is fetched from the relay instead of waited for. */
	static final long WAIT_AHEAD = 4L << 20;
	private static final long STALL_NANOS = 60_000_000_000L;
	/** Waiting this long for the download is enough: the relay serves the range at once. */
	private static final long SWITCH_NANOS = 3_000_000_000L;

	private final MediaCache cache;
	private HttpServer server;
	private java.util.concurrent.ExecutorService workers;

	LocalStream(MediaCache cache) {
		this.cache = cache;
	}

	synchronized String url(MediaCache.Download download) {
		if (server == null) {
			try {
				server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 16);
				server.createContext("/s/", this::serve);
				workers = Executors.newVirtualThreadPerTaskExecutor();
				server.setExecutor(workers);
				server.start();
			} catch (IOException e) {
				AbsoluteCinema.LOGGER.warn("Cannot start the local media stream, reading the relay directly", e);
				return download.uri.toString();
			}
		}
		return "http://127.0.0.1:" + server.getAddress().getPort() + "/s/" + download.id;
	}

	/**
	 * Stops the server. Its dispatcher thread is not a daemon: left running it keeps the game from ever closing.
	 * The next {@link #url} starts it again.
	 */
	synchronized void stop() {
		if (server != null) {
			server.stop(0);
			server = null;
		}
		if (workers != null) {
			// requests still streaming end with their connections; no new ones are taken
			workers.shutdown();
			workers = null;
		}
	}

	private void serve(HttpExchange exchange) throws IOException {
		try (exchange) {
			Matcher path = PATH.matcher(exchange.getRequestURI().getPath());
			MediaCache.Download download = path.matches() ? cache.byId(path.group(1)) : null;
			if (download == null || !waitForSize(download)) {
				exchange.sendResponseHeaders(404, -1);
				return;
			}
			long total = download.total;
			long start = 0;
			long end = total - 1;
			String range = exchange.getRequestHeaders().getFirst("Range");
			if (range != null) {
				Matcher match = RANGE.matcher(range.strip());
				if (!match.matches() || Long.parseLong(match.group(1)) >= total) {
					exchange.getResponseHeaders().set("Content-Range", "bytes */" + total);
					exchange.sendResponseHeaders(416, -1);
					return;
				}
				start = Long.parseLong(match.group(1));
				if (!match.group(2).isEmpty()) {
					end = Math.min(end, Long.parseLong(match.group(2)));
				}
				if (end < start) {
					exchange.getResponseHeaders().set("Content-Range", "bytes */" + total);
					exchange.sendResponseHeaders(416, -1);
					return;
				}
				exchange.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + total);
			}
			exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
			long length = end - start + 1;
			exchange.sendResponseHeaders(range == null ? 200 : 206, length);
			boolean remote = !download.complete && (start > download.downloaded + WAIT_AHEAD || download.playheadOutOfReach());
			Debug.log("stream {} bytes {}-{} of {}: {} (downloaded {})", download.id, start, end, total,
					remote ? "from the relay" : "from disk", download.downloaded);
			if (remote) {
				fromRelay(download, start, end, exchange.getResponseBody());
			} else {
				fromDisk(download, start, end, exchange.getResponseBody());
			}
		} catch (IOException e) {
			// FFmpeg closed the connection, usually for a seek
			Debug.log("stream request ended: {}", e.getMessage());
		}
	}

	/** The first response of the relay gives the size: wait for it a little. */
	private static boolean waitForSize(MediaCache.Download download) {
		long deadline = System.nanoTime() + 15_000_000_000L;
		while (download.total <= 0 && !download.cancelled && System.nanoTime() < deadline) {
			sleep(50);
		}
		return download.total > 0;
	}

	private static void fromDisk(MediaCache.Download download, long start, long end, OutputStream out)
			throws IOException {
		long position = start;
		long lastProgress = System.nanoTime();
		ByteBuffer buffer = ByteBuffer.allocate(1 << 16);
		try (FileChannel channel = FileChannel.open(download.bytes(), StandardOpenOption.READ)) {
			while (position <= end) {
				long available = download.complete ? download.total : download.downloaded;
				if (position >= available) {
					if (download.cancelled || System.nanoTime() - lastProgress > STALL_NANOS) {
						Debug.log("stream {} gave up waiting at byte {}", download.id, position);
						return;
					}
					// the download is not coming here (a late joiner far into the film, or it stalled): take the
					// rest from the relay instead of waiting for bytes that may never arrive
					if (download.playheadOutOfReach() || System.nanoTime() - lastProgress > SWITCH_NANOS) {
						Debug.log("stream {} switches to the relay at byte {} (downloaded {}, out of reach {})",
								download.id, position, available, download.playheadOutOfReach());
						fromRelay(download, position, end, out);
						return;
					}
					sleep(20);
					continue;
				}
				buffer.clear().limit((int) Math.min(buffer.capacity(), Math.min(available, end + 1) - position));
				int read = channel.read(buffer, position);
				if (read <= 0) {
					sleep(20);
					continue;
				}
				out.write(buffer.array(), 0, read);
				position += read;
				download.read(position);
				lastProgress = System.nanoTime();
			}
		}
	}

	private static void fromRelay(MediaCache.Download download, long start, long end, OutputStream out)
			throws IOException {
		HttpURLConnection connection = (HttpURLConnection) download.uri.toURL().openConnection();
		ru.deelter.absolutecinema.client.net.RelayAuth.apply(connection);
		connection.setInstanceFollowRedirects(false);
		connection.setConnectTimeout(10_000);
		connection.setReadTimeout(30_000);
		connection.setRequestProperty("Range", "bytes=" + start + "-" + end);
		try {
			if (connection.getResponseCode() != 206 || !("bytes " + start + "-" + end + "/" + download.total)
					.equals(connection.getHeaderField("Content-Range"))) {
				throw new IOException("Relay returned an unexpected byte range");
			}
			try (InputStream in = connection.getInputStream()) {
				DownloadPacing.Reader reader = new DownloadPacing.Reader();
				byte[] buffer = new byte[8192];
				long position = start;
				while (!download.cancelled && position <= end) {
					int read = in.read(buffer, 0, (int) Math.min(buffer.length, end - position + 1));
					if (read < 0) break;
					try {
						MediaCache.pace(reader, download, position, read);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						return;
					}
					out.write(buffer, 0, read);
					position += read;
					download.read(position);
				}
			}
		} finally {
			connection.disconnect();
		}
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
