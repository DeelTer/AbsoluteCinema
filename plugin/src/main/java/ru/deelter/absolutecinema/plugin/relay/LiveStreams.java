package ru.deelter.absolutecinema.plugin.relay;

import org.slf4j.Logger;
import ru.deelter.absolutecinema.plugin.tools.Tool;
import ru.deelter.absolutecinema.plugin.tools.ToolManager;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Live streams, relayed instead of downloaded. The server takes each stream once: yt-dlp writes it to its standard
 * output, FFmpeg cuts it without re-encoding into two-second HLS segments in {@code relay/live/<key>/}, keeping
 * the last half minute. Players read the playlist from the relay, never from Twitch or YouTube.
 * <p>
 * Screens showing the same channel share one stream. When the last screen lets go of it, or the broadcast ends,
 * both processes stop and the folder is removed.
 */
public final class LiveStreams implements AutoCloseable {

	private static final int READY_SEGMENTS = 3;
	private static final long READY_TIMEOUT_SECONDS = 60;

	private final Logger logger;
	private final ToolManager tools;
	private final Path root;
	private final Map<String, Live> streams = new ConcurrentHashMap<>();

	private final class Live {
		final String key;
		final Path dir;
		final Set<UUID> screens = new HashSet<>();
		final Deque<String> errors = new ArrayDeque<>();
		final CompletableFuture<MediaEntry> ready = new CompletableFuture<>();
		Process ytDlp;
		Process ffmpeg;
		volatile boolean stopped;
		/** The broadcast's title, as yt-dlp tells it; empty until then. */
		volatile String title = "";

		Live(String key) {
			this.key = key;
			this.dir = root.resolve(key);
		}

		synchronized void error(String line) {
			errors.addLast(line);
			while (errors.size() > 20) {
				errors.removeFirst();
			}
		}

		/** yt-dlp's own ERROR line says most, FFmpeg only sees that nothing came */
		synchronized String lastError() {
			for (String line : errors.reversed()) {
				if (line.startsWith("ERROR:")) {
					return line.substring(6).strip();
				}
			}
			return errors.isEmpty() ? "the stream did not start" : errors.getLast();
		}
	}

	public LiveStreams(Logger logger, ToolManager tools, Path relayRoot) {
		this.logger = logger;
		this.tools = tools;
		this.root = relayRoot.resolve("live");
		deleteTree(root);
	}

	/**
	 * Starts relaying, or joins a running relay of the same channel.
	 *
	 * @param onEnd told with the key once the broadcast ends or fails after it started, from any thread
	 */
	public synchronized CompletableFuture<MediaEntry> start(MediaSource source, UUID screen, ImportSettings settings,
	                                                       Consumer<String> onEnd) {
		String key = "live-" + source.key().replaceAll("[^a-z0-9-]", "");
		if (key.length() > 40) {
			key = key.substring(0, 40);
		}
		Live running = streams.get(key);
		if (running != null && !running.stopped) {
			running.screens.add(screen);
			return running.ready;
		}
		if (streams.size() >= settings.maxLiveStreams()) {
			return CompletableFuture.failedFuture(new IOException(
					"too many live streams at once: raise sources.max-live-streams"));
		}
		Live live = new Live(key);
		live.screens.add(screen);
		streams.put(key, live);
		try {
			launch(live, source, settings, onEnd);
		} catch (IOException e) {
			stop(live);
			return CompletableFuture.failedFuture(e);
		}
		return live.ready;
	}

	private void launch(Live live, MediaSource source, ImportSettings settings, Consumer<String> onEnd)
			throws IOException {
		Files.createDirectories(live.dir);
		Thread.ofVirtual().start(() -> run(live, source, settings, onEnd));
		Thread.ofVirtual().start(() -> waitReady(live, source));
	}

	/**
	 * Keeps the relay going: finds the stream's addresses, lets FFmpeg read and cut them, and when FFmpeg stops
	 * (stream addresses expire after hours, a network hiccup) finds them again. Only when yt-dlp says there is no
	 * live stream any more is the broadcast over.
	 */
	private void run(Live live, MediaSource source, ImportSettings settings, Consumer<String> onEnd) {
		int failures = 0;
		boolean everReady = false;
		while (!live.stopped && failures < 4) {
			List<String> urls;
			try {
				urls = resolve(live, source, settings);
			} catch (IOException e) {
				live.error("ERROR: " + e.getMessage());
				break;
			}
			try {
				live.ffmpeg = new ProcessBuilder(cutCommand(live, urls)).start();
				Thread.ofVirtual().start(() -> readErrors(live, live.ffmpeg.getErrorStream()));
				live.ffmpeg.getOutputStream().close();
				long started = System.nanoTime();
				live.ffmpeg.waitFor();
				everReady |= live.ready.isDone() && !live.ready.isCompletedExceptionally();
				// a run that lasted a while was fine: start counting failures again
				failures = System.nanoTime() - started > TimeUnit.MINUTES.toNanos(1) ? 0 : failures + 1;
			} catch (IOException e) {
				live.error("ERROR: " + e.getMessage());
				failures++;
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		if (!live.ready.isDone()) {
			live.ready.completeExceptionally(new IOException(live.lastError()));
		}
		if (!live.stopped) {
			logger.info("Live stream {} ended: {}", live.key, live.lastError());
			stop(live);
			if (everReady || live.ready.isDone() && !live.ready.isCompletedExceptionally()) {
				onEnd.accept(live.key);
			}
		}
	}

	/** Asks yt-dlp for the stream's media addresses: one muxed, or video and audio apart. */
	private List<String> resolve(Live live, MediaSource source, ImportSettings settings) throws IOException {
		int height = settings.liveMaxHeight();
		List<String> command = new ArrayList<>(tools.requireCommand(Tool.YT_DLP));
		command.addAll(List.of("--ignore-config", "--no-plugin-dirs", "--no-cache-dir", "--no-colors",
				"--no-warnings", "-O", "TITLE %(title)s", "-O", "%(urls)s",
				"-f", "bv*[height<=" + height + "][vcodec^=avc1]+ba/b[height<=" + height + "]/bv*[height<=" + height
						+ "]+ba/b"));
		if (tools.status(Tool.DENO).ready()) {
			Path runtime = tools.status(Tool.DENO).path();
			String name = runtime.getFileName().toString().startsWith("bun") ? "bun" : "deno";
			command.addAll(List.of("--js-runtimes", name + ":" + runtime));
		}
		if (!settings.proxy().isBlank()) {
			command.addAll(List.of("--proxy", settings.proxy()));
		}
		if (!settings.cookiesFile().isBlank() && Files.isRegularFile(Path.of(settings.cookiesFile()))) {
			command.addAll(List.of("--cookies", settings.cookiesFile()));
		}
		command.add("--");
		command.add(source.target());
		List<String> urls = new ArrayList<>();
		Processes.Result result = Processes.run(command, 90, line -> {
			if (line.startsWith("TITLE ")) {
				// YouTube adds the date and time to a live title: what it is, not when it was asked
				live.title = line.substring(6).replaceFirst("\\s*\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}$", "").strip();
			} else if (line.startsWith("http")) {
				synchronized (urls) {
					urls.add(line.strip());
				}
			} else if (!line.isBlank()) {
				live.error(line.strip());
			}
		});
		synchronized (urls) {
			if (!result.ok() || urls.isEmpty()) {
				throw new IOException(live.lastError());
			}
			return List.copyOf(urls.subList(0, Math.min(2, urls.size())));
		}
	}

	private List<String> cutCommand(Live live, List<String> urls) throws IOException {
		List<String> command = new ArrayList<>(List.of(tools.require(Tool.FFMPEG).toString(), "-nostdin",
				"-hide_banner", "-loglevel", "error"));
		for (String url : urls) {
			command.addAll(List.of("-protocol_whitelist", "file,http,https,tcp,tls,crypto,hls",
					"-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "5",
					"-live_start_index", "-3", "-i", url));
		}
		command.addAll(urls.size() > 1
				? List.of("-map", "0:v:0", "-map", "1:a:0")
				: List.of("-map", "0:v:0?", "-map", "0:a:0?"));
		command.addAll(List.of("-c", "copy", "-f", "hls", "-hls_time", "2", "-hls_list_size", "15",
				"-hls_flags", "delete_segments+omit_endlist+independent_segments",
				"-hls_segment_filename", live.dir.resolve("seg-%06d.ts").toString(),
				live.dir.resolve("index.m3u8").toString()));
		return command;
	}

	private static void readErrors(Live live, InputStream stream) {
		try (BufferedReader in = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
			for (String line; (line = in.readLine()) != null; ) {
				if (!line.isBlank()) {
					live.error(line.strip());
				}
			}
		} catch (IOException ignored) {
			// the process went away
		}
	}

	/** Ready once the playlist holds a few segments, so players start with something to buffer. */
	private void waitReady(Live live, MediaSource source) {
		Path playlist = live.dir.resolve("index.m3u8");
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(READY_TIMEOUT_SECONDS);
		try {
			while (!live.stopped && !live.ready.isDone() && System.nanoTime() < deadline) {
				if (Files.isRegularFile(playlist)) {
					String text = Files.readString(playlist);
					if (text.split("#EXTINF", -1).length - 1 >= READY_SEGMENTS) {
						// the channel name: "@LofiGirl" from ".../@LofiGirl/live", "somechannel" from "twitch.tv/somechannel"
						String[] parts = source.target().split("/");
						String channel = parts[parts.length - 1];
						if (channel.equals("live") && parts.length > 1) {
							channel = parts[parts.length - 2];
						}
						if (channel.startsWith("watch?")) {
							channel = source.kind().label();
						}
						String name = live.title.isBlank() || live.title.equals("NA") ? channel : live.title;
						live.ready.complete(new MediaEntry(live.key, "live/" + live.key + "/index.m3u8", "",
								name, source.kind().label(), 0, false, source.kind().label() + " • LIVE", true));
						return;
					}
				}
				Thread.sleep(500);
			}
			if (!live.ready.isDone()) {
				live.ready.completeExceptionally(new IOException("the stream did not start: " + live.lastError()));
				stop(live);
			}
		} catch (IOException e) {
			live.ready.completeExceptionally(e);
			stop(live);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/** A screen no longer shows this stream; the last one to let go stops it. */
	public synchronized void release(String key, UUID screen) {
		Live live = streams.get(key);
		if (live != null) {
			live.screens.remove(screen);
			if (live.screens.isEmpty()) {
				stop(live);
			}
		}
	}

	private synchronized void stop(Live live) {
		live.stopped = true;
		streams.remove(live.key, live);
		for (Process process : new Process[]{live.ytDlp, live.ffmpeg}) {
			if (process != null) {
				process.descendants().forEach(ProcessHandle::destroyForcibly);
				process.destroyForcibly();
			}
		}
		deleteTree(live.dir);
	}

	public synchronized int running() {
		return streams.size();
	}

	@Override
	public synchronized void close() {
		for (Live live : List.copyOf(streams.values())) {
			stop(live);
		}
	}

	private static void deleteTree(Path dir) {
		if (!Files.exists(dir)) {
			return;
		}
		try (Stream<Path> files = Files.walk(dir)) {
			for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
				Files.deleteIfExists(file);
			}
		} catch (IOException ignored) {
			// segments still open on Windows; removed on next start
		}
	}
}
