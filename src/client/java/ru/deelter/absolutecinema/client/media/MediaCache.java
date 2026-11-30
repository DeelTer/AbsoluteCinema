package ru.deelter.absolutecinema.client.media;

import net.fabricmc.loader.api.FabricLoader;
import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.client.config.ClientConfig;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/**
 * Preloads media from the server's relay onto disk, continuing where it stopped, and keeps it for next time.
 * Playback reads the relay over HTTP until the file is complete and the local copy after that, so a seek never
 * waits on the network once the download is done.
 */
public final class MediaCache {

	public static final MediaCache INSTANCE = new MediaCache();

	private static final long MAX_FILE = 8L << 30;

	private final Path folder = FabricLoader.getInstance().getGameDir().resolve("absolutecinema/cache");
	private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
	private final Map<String, Download> downloads = new ConcurrentHashMap<>();

	/** One file being downloaded or done. Fields are read from any thread. */
	public static final class Download {
		public final URI uri;
		public final Path file;
		private final Path part;
		volatile long downloaded;
		volatile long total = -1;
		volatile boolean complete;
		volatile String error;
		/** A live stream: never downloaded, always read from the relay. */
		final boolean live;

		Download(URI uri, Path file) {
			this(uri, file, false);
		}

		Download(URI uri, Path file, boolean live) {
			this.live = live;
			this.uri = uri;
			this.file = file;
			this.part = file.resolveSibling(file.getFileName() + ".part");
		}

		public boolean complete() {
			return complete;
		}

		public String error() {
			return error;
		}

		/** @return 0..1, the share downloaded */
		public float progress() {
			if (live) {
				return 1F;
			}
			long t = total;
			return complete ? 1F : t <= 0 ? 0F : (float) Math.min(1.0, (double) downloaded / t);
		}

		/** What FFmpeg should read: the local file once complete, the relay before. */
		public String input() {
			return complete && !live ? file.toString() : uri.toString();
		}
	}

	private MediaCache() {
	}

	public Download get(URI uri) {
		return downloads.computeIfAbsent(uri.toString(), key -> {
			Download download = new Download(uri, folder.resolve(name(uri)));
			if (Files.isRegularFile(download.file)) {
				download.complete = true;
				touch(download.file);
			} else {
				executor.execute(() -> run(download));
			}
			return download;
		});
	}

	/** Drops finished and failed downloads from memory; running ones keep going. */
	public void forgetIdle() {
		downloads.values().removeIf(d -> d.complete || d.error != null);
	}

	/** A live stream's playlist: nothing to download, playback reads the relay. */
	public Download live(URI uri) {
		return new Download(uri, folder.resolve("live"), true);
	}

	public boolean isLive(Download download) {
		return download.live;
	}

	/** Forgets a failed download so the next {@link #get} tries again. */
	public void retry(Download download) {
		if (download.error != null) {
			downloads.remove(download.uri.toString(), download);
		}
	}

	private void run(Download download) {
		try {
			Files.createDirectories(folder);
			trim();
			for (int attempt = 0; attempt < 5 && !download.complete; attempt++) {
				try {
					fetch(download);
				} catch (IOException e) {
					download.error = e.getMessage();
					Thread.sleep(1000L << attempt);
				}
			}
			if (download.complete) {
				download.error = null;
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (IOException e) {
			download.error = e.getMessage();
		}
	}

	private void fetch(Download download) throws IOException {
		long have = Files.isRegularFile(download.part) ? Files.size(download.part) : 0;
		HttpURLConnection connection = (HttpURLConnection) download.uri.toURL().openConnection();
		connection.setInstanceFollowRedirects(false);
		connection.setConnectTimeout(10_000);
		connection.setReadTimeout(30_000);
		if (have > 0) {
			connection.setRequestProperty("Range", "bytes=" + have + "-");
		}
		try {
			int status = connection.getResponseCode();
			if (status == 200) {
				have = 0;
			} else if (status != 206) {
				throw new IOException("relay answered HTTP " + status);
			}
			long length = connection.getContentLengthLong();
			download.total = length < 0 ? -1 : have + length;
			if (download.total > MAX_FILE) {
				throw new IOException("file too large");
			}
			download.downloaded = have;
			try (InputStream in = connection.getInputStream();
			     OutputStream out = Files.newOutputStream(download.part, StandardOpenOption.CREATE,
					     have > 0 ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING,
					     StandardOpenOption.WRITE)) {
				byte[] buffer = new byte[1 << 16];
				for (int read; (read = in.read(buffer)) != -1; ) {
					out.write(buffer, 0, read);
					download.downloaded += read;
					if (download.downloaded > MAX_FILE) {
						throw new IOException("file too large");
					}
				}
			}
			if (download.total > 0 && download.downloaded != download.total) {
				throw new IOException("download cut short");
			}
			Files.move(download.part, download.file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
			download.complete = true;
		} finally {
			connection.disconnect();
		}
	}

	/** Deletes what was used longest ago until the folder fits the limit. */
	private void trim() {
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
				boolean busy = downloads.values().stream().anyMatch(d -> d.file.equals(file) || d.part.equals(file));
				if (!busy) {
					used -= Files.size(file);
					Files.deleteIfExists(file);
				}
			}
		} catch (IOException e) {
			AbsoluteCinema.LOGGER.debug("Cannot trim media cache", e);
		}
	}

	private static void touch(Path file) {
		try {
			Files.setLastModifiedTime(file, FileTime.from(Instant.now()));
		} catch (IOException ignored) {
			// only a hint for trimming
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
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(uri.toString().getBytes(StandardCharsets.UTF_8));
			String path = uri.getPath();
			String extension = path.substring(path.lastIndexOf('.') + 1).replaceAll("[^a-z0-9]", "");
			return HexFormat.of().formatHex(digest, 0, 12) + "." + extension;
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}
