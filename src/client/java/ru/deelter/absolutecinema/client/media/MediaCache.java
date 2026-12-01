package ru.deelter.absolutecinema.client.media;

import net.fabricmc.loader.api.FabricLoader;
import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.client.Debug;
import ru.deelter.absolutecinema.client.config.ClientConfig;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Downloads media from the server's relay onto disk, once, at a measured pace.
 * <p>
 * Each file is fetched by exactly one connection, never faster than a few times its own bitrate, so a film doesn't
 * fill the player's line and the game's own packets keep flowing. Playback reads the same bytes back through
 * {@link LocalStream}, waiting for what is not there yet, so nothing is fetched twice. A download nobody watches
 * any more is stopped. Files not played for {@code cacheKeepMinutes} are deleted, and the whole folder is emptied
 * when the game starts, so the cache never piles up.
 */
public final class MediaCache {

	public static final MediaCache INSTANCE = new MediaCache();

	private static final long MAX_FILE = 8L << 30;
	private static final int CHUNK_BYTES = 8 << 10;
	/** cacheMb as a hard cap over every download together. */
	private final CacheBudget budget = new CacheBudget(() -> (long) ClientConfig.get().cacheMb << 20, this::trim);
	private final Path folder = FabricLoader.getInstance().getGameDir().resolve("absolutecinema/cache");
	private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
	private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(
			Thread.ofPlatform().daemon().name("cinema-cache-cleaner").factory());
	private final Map<String, Download> downloads = new ConcurrentHashMap<>();
	private final LocalStream local = new LocalStream(this);

	/** One file being downloaded or done. Fields are read from any thread. */
	public static final class Download {
		public final URI uri;
		public final Path file;
		final Path part;
		final String id;
		final long durationNanos;
		volatile long downloaded;
		volatile long total = -1;
		volatile boolean complete;
		/** Renamed from .part to its final name; on Windows that waits until no reader holds the part open. */
		volatile boolean moved;
		volatile boolean cancelled;
		/** The download thread gave up after several failures in a row: a new one may start. */
		volatile boolean failed;
		volatile String error;
		volatile long lastUsedNanos = System.nanoTime();
		/** Where playback is or will be, media nanoseconds; -1 before anyone knows. Downloads stay near it. */
		volatile long playheadNanos = -1;
		/** Why the download waits, for the debug log: logged once per change. */
		volatile String pausedWhy;
		/** Screens using it: when it drops to zero the download stops. */
		final AtomicInteger users = new AtomicInteger();
		/** A live stream: never downloaded, always read from the relay. */
		final boolean live;


		Download(URI uri, Path file, String id, long durationNanos, boolean live) {
			this.live = live;
			this.uri = uri;
			this.file = file;
			this.id = id;
			this.durationNanos = durationNanos;
			// a part of its own: a download stopped a moment ago may still be closing, and must not touch this one's
			this.part = file.resolveSibling(file.getFileName() + "." + Long.toHexString(System.nanoTime()) + ".part");
		}

		public boolean complete() {
			return complete;
		}

		/** Tells the download where playback is, so it fetches only the next stretch, not the whole file. */
		public void playhead(long nanos) {
			playheadNanos = nanos;
		}

		/** The byte the decoders read last, and the playhead at that moment: what the file really is there. */
		volatile long readByte = -1;
		volatile long readAtPlayhead = -1;

		/** A decoder read up to {@code position}: remembered with the current playhead. */
		void read(long position) {
			readByte = position;
			readAtPlayhead = playheadNanos;
		}

		/**
		 * The byte where media time {@code nanos} is. From the average bitrate, unless the decoders showed that
		 * the file is denser here (videos are not constant bitrate: a busy opening can run at three times the
		 * average); then from the real reading point and the denser rate, so the download is not fooled into
		 * waiting while playback runs past it.
		 */
		long byteAt(long nanos) {
			if (total <= 0 || durationNanos <= 0) {
				return Long.MAX_VALUE;
			}
			long average = (long) (total * Math.clamp((double) nanos / durationNanos, 0.0, 1.0));
			long at = readByte;
			long when = readAtPlayhead;
			// only once playback is well under way: early on the decoders' read-ahead (seconds of audio) over a
			// second or two of playback looks like a file many times denser than it is, and everything would
			// count as needed now, downloaded at full speed
			if (at <= 0 || when <= 10_000_000_000L) {
				return average;
			}
			double averageRate = (double) total / durationNanos;
			double rate = Math.clamp((double) at / when, averageRate, averageRate * 3);
			long measured = (long) (at + (nanos - when) * rate);
			return Math.clamp(Math.max(average, measured), 0, total);
		}

		/** How far the download may go now: up to the playhead plus the buffer ahead. */
		long allowedBytes() {
			if (total <= 0 || durationNanos <= 0) {
				return Long.MAX_VALUE;
			}
			long ahead = Math.max(10, ClientConfig.get().bufferAheadSeconds) * 1_000_000_000L;
			long from = Math.max(0, playheadNanos);
			return Math.min(total, byteAt(from + ahead) + (1L << 20));
		}

		/** Where a paused download starts again: a third of the window below its end. */
		long resumeBytes() {
			long allowed = allowedBytes();
			if (allowed == Long.MAX_VALUE || allowed >= total) {
				return allowed;
			}
			long ahead = Math.max(10, ClientConfig.get().bufferAheadSeconds) * 1_000_000_000L;
			return allowed - (byteAt(Math.max(0, playheadNanos) + ahead) - byteAt(Math.max(0, playheadNanos))) / 3;
		}

		/**
		 * A late joiner far into the film: downloading from the start would fetch what nobody watches. Playback
		 * then reads the relay directly for its range, see {@link LocalStream}.
		 */
		boolean playheadOutOfReach() {
			return playheadNanos > 0 && byteAt(playheadNanos) > downloaded + LocalStream.WAIT_AHEAD;
		}

		public String error() {
			return error;
		}

		/** One line for the debug snapshot. */
		public String debugLine() {
			long playheadByte = byteAt(Math.max(0, playheadNanos));
			long aheadBytes = downloaded - playheadByte;
			double byteRate = total > 0 && durationNanos > 0 ? (double) total / (durationNanos / 1e9) : 0;
			return String.format(java.util.Locale.ROOT,
					"download %s/%s (%s), %s; playhead at byte %s (read %s), buffered %s s ahead; window to %s%s%s",
					mb(downloaded), mb(total), complete ? "complete" : failed ? "FAILED" : cancelled ? "cancelled"
							: "running", pausedWhy == null ? "fetching" : "waiting: " + pausedWhy, mb(playheadByte),
					mb(readByte), byteRate <= 0 ? "?" : aheadBytes < 0 ? "0 (behind playback: read from the relay)"
							: String.format(java.util.Locale.ROOT, "%.1f", aheadBytes / byteRate),
					mb(allowedBytes()), error == null ? "" : "; last error: " + error, live ? "; live" : "");
		}

		private static String mb(long bytes) {
			return bytes < 0 ? "?" : bytes == Long.MAX_VALUE ? "all"
					: String.format(java.util.Locale.ROOT, "%.2f MB", bytes / 1048576.0);
		}

		public boolean failed() {
			return failed;
		}

		/** @return 0..1, the share downloaded */
		public float progress() {
			if (live) {
				return 1F;
			}
			long t = total;
			return complete ? 1F : t <= 0 ? 0F : (float) Math.min(1.0, (double) downloaded / t);
		}

		/** Where the bytes so far are: the finished file, or the part being written. */
		Path bytes() {
			return moved ? file : part;
		}

		/**
		 * What FFmpeg should read: the local file once complete; before that the local stream, which serves what
		 * is downloaded and waits for the rest. A live stream reads the relay directly.
		 */
		public String input() {
			lastUsedNanos = System.nanoTime();
			if (live) {
				return uri.toString();
			}
			return complete ? bytes().toString() : INSTANCE.local.url(this);
		}
	}

	private MediaCache() {
		cleaner.scheduleWithFixedDelay(this::clean, 1, 1, TimeUnit.MINUTES);
	}

	/** Empties the folder: called once when the game starts. */
	public void clearOnStart() {
		if (!ClientConfig.get().clearCacheOnStart) {
			return;
		}
		deleteAll(folder);
	}

	/** A screen starts using this file: download it if needed. */
	public Download acquire(URI uri, long durationNanos) {
		Download download = downloads.compute(uri.toString(), (key, existing) -> {
			// reuse unless it was stopped, gave up, or its finished file was cleaned away meanwhile
			if (existing != null && !existing.cancelled && !existing.failed
					&& (!existing.complete || Files.isRegularFile(existing.bytes()))) {
				return existing;
			}
			Download fresh = new Download(uri, folder.resolve(name(uri)), hash(uri.toString()), durationNanos, false);
			if (Files.isRegularFile(fresh.file)) {
				fresh.complete = true;
				fresh.moved = true;
				touch(fresh.file);
			} else {
				executor.execute(() -> run(fresh));
			}
			Debug.log("download {} for {}: {}", fresh.id, uri, fresh.complete ? "already on disk" : "starting");
			return fresh;
		});
		download.users.incrementAndGet();
		download.lastUsedNanos = System.nanoTime();
		return download;
	}

	/** A screen no longer uses this file. The last one to let go stops its download. */
	public void release(Download download) {
		if (download == null || download.live) {
			return;
		}
		download.lastUsedNanos = System.nanoTime();
		if (download.users.decrementAndGet() <= 0 && !download.complete) {
			download.cancelled = true;
			downloads.remove(download.uri.toString(), download);
		}
	}

	/** A live stream's playlist: nothing to download, playback reads the relay. */
	public Download live(URI uri) {
		return new Download(uri, folder.resolve("live"), "live", 0, true);
	}

	/** Stops every download, for a disconnect. Finished files stay until the cleaner removes them. */
	public void stopAll() {
		for (Download download : downloads.values()) {
			download.cancelled = true;
		}
		downloads.clear();
		local.stop();
	}

	/** The game closes: stop everything, threads included. */
	public void shutdown() {
		stopAll();
		cleaner.shutdownNow();
		executor.shutdownNow();
	}

	Download byId(String id) {
		for (Download download : downloads.values()) {
			if (download.id.equals(id)) {
				return download;
			}
		}
		return null;
	}

	private void run(Download download) {
		try {
			Files.createDirectories(folder);
			budget.measured(trim());
			int failures = 0;
			while (!download.complete && !download.cancelled && failures < 6) {
				// once full, resume only when a good part of the window is used up: one longer fetch, not one a second
				long resumeAt = download.pausedWhy == null ? download.allowedBytes() : download.resumeBytes();
				if (download.total > 0 && (download.downloaded >= resumeAt || download.playheadOutOfReach())) {
					// far enough ahead, or nothing useful to fetch from here: wait without holding a connection
					String why = download.playheadOutOfReach() ? "playback is far ahead, the relay serves it"
							: "far enough ahead of playback";
					if (!why.equals(download.pausedWhy)) {
						download.pausedWhy = why;
						Debug.log("download {} waits at {} of {} bytes: {}", download.id, download.downloaded,
								download.total, why);
					}
					Thread.sleep(500);
					continue;
				}
				if (!budget.hasRoom(CHUNK_BYTES)) {
					// full of what is being watched: wait for room, playback reads the relay meanwhile
					if (!"the cache is full (cacheMb)".equals(download.pausedWhy)) {
						download.pausedWhy = "the cache is full (cacheMb)";
						Debug.log("download {} waits at {} bytes: the cache is full", download.id, download.downloaded);
					}
					Thread.sleep(2000);
					continue;
				}
				download.pausedWhy = null;
				long before = download.downloaded;
				try {
					fetch(download);
				} catch (IOException e) {
					download.error = e.getMessage();
					failures = download.downloaded > before ? 1 : failures + 1;
					Debug.log("download {} failed ({} in a row): {}", download.id, failures, e.getMessage());
					Thread.sleep(1000L << Math.min(failures, 4));
					continue;
				}
				failures = 0;
				download.error = null;
			}
			if (download.complete) {
				download.error = null;
			} else if (!download.cancelled) {
				download.failed = true;
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (IOException e) {
			download.error = e.getMessage();
		}
		if (download.cancelled && !download.complete) {
			try {
				Files.deleteIfExists(download.part);
			} catch (IOException ignored) {
				// the cleaner takes it later
			}
		}
	}

	/** The cache's disk budget, for the debug snapshot. */
	public String budgetLine() {
		return String.format(java.util.Locale.ROOT, "cache %.0f of %d MB, %d downloads", budget.usedBytes() / 1048576.0,
				ClientConfig.get().cacheMb, downloads.size());
	}

	private void fetch(Download download) throws IOException, InterruptedException {
		long have = Files.isRegularFile(download.part) ? Files.size(download.part) : 0;
		HttpURLConnection connection = (HttpURLConnection) download.uri.toURL().openConnection();
		ru.deelter.absolutecinema.client.net.RelayAuth.apply(connection);
		connection.setInstanceFollowRedirects(false);
		connection.setConnectTimeout(10_000);
		connection.setReadTimeout(30_000);
		if (have > 0) {
			connection.setRequestProperty("Range", "bytes=" + have + "-");
		}
		try {
			int status = connection.getResponseCode();
			if (status == 416 && have > 0) {
				// asked past the end: the part may be whole already (the game stopped before renaming it)
				String range = connection.getHeaderField("Content-Range");
				if (range != null && range.strip().equals("bytes */" + have)) {
					download.total = have;
					download.downloaded = have;
					download.complete = true;
					moveFinished(download);
					return;
				}
				Files.deleteIfExists(download.part);
				throw new IOException("relay refused the range, starting over");
			}
			ByteRange range = ByteRange.of(status, connection.getHeaderField("Content-Range"),
					connection.getContentLengthLong(), have);
			have = range.start();
			download.total = range.total();
			if (download.total > MAX_FILE || range.end() >= MAX_FILE) {
				throw new IOException("file too large");
			}
			download.downloaded = have;
			long received = 0;
			DownloadPacing.Reader reader = new DownloadPacing.Reader();
			try (InputStream in = connection.getInputStream();
			     OutputStream out = Files.newOutputStream(download.part, StandardOpenOption.CREATE,
					     have > 0 ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING,
					     StandardOpenOption.WRITE)) {
				byte[] buffer = new byte[CHUNK_BYTES];
				for (int read; (read = in.read(buffer)) != -1; ) {
					if (download.cancelled || download.playheadOutOfReach()) return;
					if (range.end() >= 0 && received + read > range.length()) {
						throw new IOException("relay sent more than the range it named");
					}
					if (!budget.reserve(read)) {
						// the cache is full and nothing can be freed: stop here, the loop waits for room
						download.pausedWhy = "the cache is full (cacheMb)";
						return;
					}
					boolean written = false;
					try {
						pace(reader, download, download.downloaded, read);
						out.write(buffer, 0, read);
						out.flush();
						written = true;
					} finally {
						if (written) {
							budget.written(read);
						} else {
							budget.cancel(read);
						}
					}
					download.downloaded += read;
					received += read;
					if (download.downloaded < download.total && download.downloaded >= download.allowedBytes()) return;
				}
			}
			if (range.end() >= 0 && received < range.length()) {
				throw new IOException("download cut short");
			}
			if (!ByteRange.complete(download.downloaded, download.total)) {
				// a shorter range than the rest of the file, all of it arrived: the next fetch goes on from here
				return;
			}
			download.complete = true;
			Debug.log("download {} complete, {} bytes", download.id, download.total);
			moveFinished(download);
		} finally {
			connection.disconnect();
		}
	}

	static void pace(DownloadPacing.Reader reader, Download d, long position, int bytes) throws InterruptedException {
		ClientConfig config = ClientConfig.get();
		double target = DownloadPacing.target(d.total, d.durationNanos, position,
				d.byteAt(Math.max(0, d.playheadNanos)), config.bufferAheadSeconds);
		long limit = config.downloadLimitMbps * 125_000L;
		long now = System.nanoTime();
		long playhead = d.byteAt(Math.max(0, d.playheadNanos));
		// what playback needs this moment is never held back: the file's header (FFmpeg reads its index before
		// the first frame, a megabyte or two on a long video) and the next few seconds from the playhead. Paced,
		// a late joiner's decoder waited longer for its header than the stall watchdog, which restarted it, again.
		if (!neededNow(d, position, playhead)) {
			double floor = DownloadPacing.floor(d.total, d.durationNanos, position, playhead);
			TimeUnit.NANOSECONDS.sleep(reader.reserve(now, bytes, DownloadPacing.INSTANCE.rate(target, limit, floor)));
		}
		// Only reserve shared bandwidth once this reader is ready to use it.
		TimeUnit.NANOSECONDS.sleep(DownloadPacing.INSTANCE.reserveGlobal(System.nanoTime(), bytes, limit));
	}

	private static final long HEADER_BYTES = 4L << 20;
	private static final long NEEDED_SECONDS = 3;

	/** The header, or no further than a few seconds of media past the playhead. */
	static boolean neededNow(Download d, long position, long playheadByte) {
		if (d.total <= 0 || d.durationNanos <= 0) {
			// unknown size: only the header is surely needed at once
			return position < HEADER_BYTES && playheadByte > position;
		}
		long secondBytes = (long) (d.total / (d.durationNanos / 1e9));
		long soon = playheadByte + secondBytes * NEEDED_SECONDS;
		// the header ahead of a playhead far into the file: a late joiner's decoder waits for it
		boolean header = position < HEADER_BYTES && playheadByte > HEADER_BYTES;
		// otherwise only the next few seconds of playback skip the pacing: starting from the beginning, the
		// first megabytes are paced like the rest, so they don't flood the line (and the ping) in one burst
		return header || position < soon;
	}

	/** Gives the finished file its final name, if nothing reads the part right now. */
	private static void moveFinished(Download download) {
		if (download.moved || !download.complete) {
			return;
		}
		try {
			Files.move(download.part, download.file, StandardCopyOption.REPLACE_EXISTING);
			download.moved = true;
		} catch (IOException e) {
			// open by a reader on Windows: the cleaner tries again
		}
	}

	// cleaning

	/** Removes files not played for {@code cacheKeepMinutes}, and pieces of stopped downloads. */
	private void clean() {
		try {
			if (!Files.isDirectory(folder)) {
				return;
			}
			for (Download download : downloads.values()) {
				moveFinished(download);
			}
			downloads.values().removeIf(d -> d.users.get() <= 0 && d.complete && !Files.isRegularFile(d.bytes()));
			long keep = Duration.ofMinutes(Math.max(1, ClientConfig.get().cacheKeepMinutes)).toMillis();
			long now = System.currentTimeMillis();
			List<Path> files;
			try (Stream<Path> list = Files.list(folder)) {
				files = list.filter(Files::isRegularFile).toList();
			}
			for (Path file : files) {
				if (inUse(file)) {
					continue;
				}
				if (now - modified(file).toMillis() > keep) {
					Files.deleteIfExists(file);
				}
			}
			// what is on disk now: deleted files and stopped downloads give their room back
			budget.measured(trim());
		} catch (IOException | RuntimeException e) {
			AbsoluteCinema.LOGGER.debug("Cannot clean media cache", e);
		}
	}

	private boolean inUse(Path file) {
		for (Download download : downloads.values()) {
			if ((download.file.equals(file) || download.part.equals(file)) && (download.users.get() > 0
					|| System.nanoTime() - download.lastUsedNanos < TimeUnit.MINUTES.toNanos(1))) {
				if (download.complete) {
					touch(file);
				}
				return true;
			}
		}
		return false;
	}

	/** Deletes what was used longest ago until the folder fits the limit; returns the bytes left. */
	private long trim() {
		long limit = (long) ClientConfig.get().cacheMb << 20;
		try (Stream<Path> files = Files.list(folder)) {
			var list = files.filter(Files::isRegularFile)
					.sorted(Comparator.comparing(MediaCache::modified))
					.toList();
			long used = 0;
			for (Path file : list) {
				used += Files.size(file);
			}
			for (Path file : list) {
				if (used <= limit) {
					break;
				}
				if (!inUse(file)) {
					used -= Files.size(file);
					Files.deleteIfExists(file);
				}
			}
			return used;
		} catch (IOException e) {
			AbsoluteCinema.LOGGER.debug("Cannot trim media cache", e);
			return budget.usedBytes();
		}
	}

	private static void deleteAll(Path dir) {
		if (!Files.isDirectory(dir)) {
			return;
		}
		try (Stream<Path> files = Files.list(dir)) {
			for (Path file : files.toList()) {
				Files.deleteIfExists(file);
			}
		} catch (IOException e) {
			AbsoluteCinema.LOGGER.debug("Cannot empty media cache", e);
		}
	}

	private static void touch(Path file) {
		try {
			Files.setLastModifiedTime(file, FileTime.from(Instant.now()));
		} catch (IOException ignored) {
			// only a hint for cleaning
		}
	}

	private static FileTime modified(Path file) {
		try {
			return Files.getLastModifiedTime(file);
		} catch (IOException e) {
			return FileTime.fromMillis(0);
		}
	}

	/** Same file on another server is another file: name from the whole address. */
	private static String name(URI uri) {
		String path = uri.getPath();
		String extension = path.substring(path.lastIndexOf('.') + 1).replaceAll("[^a-z0-9]", "");
		return hash(uri.toString()) + "." + extension;
	}

	private static String hash(String value) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest, 0, 12);
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}
