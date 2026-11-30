package ru.deelter.absolutecinema.plugin.relay;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleConsumer;
import java.util.stream.Stream;

/**
 * One yt-dlp download into an empty folder. Only {@link MediaSource#target()} is passed as the address, after
 * {@code --}, and the user's own yt-dlp config and plugins are ignored.
 */
final class YtDlp {

	/** The source is a live stream: it is not downloaded but relayed, see {@link LiveStreams}. */
	static final class LiveException extends IOException {
		LiveException() {
			super("live stream");
		}
	}

	/** What the download left: the media file, the thumbnail if any, and what the site said about it. */
	record Result(Path media, Path thumbnail, JsonObject info) {
	}

	/** How to run yt-dlp: its executable, or python3 and its zipapp. */
	private final List<String> runner;
	private final Path ffmpeg;
	private final Path deno;

	YtDlp(List<String> runner, Path ffmpeg, Path deno) {
		this.runner = List.copyOf(runner);
		this.ffmpeg = ffmpeg;
		this.deno = deno;
	}

	Result download(String target, Path folder, boolean audioOnly, ImportSettings settings, DoubleConsumer progress)
			throws IOException {
		List<String> command = new ArrayList<>(runner);
		command.addAll(List.of(
				"--ignore-config", "--no-plugin-dirs", "--no-playlist", "--no-cache-dir",
				"--no-write-playlist-metafiles", "--no-mtime", "--newline", "--no-colors",
				"--progress-template", "download:ACP %(progress.downloaded_bytes)s %(progress.total_bytes)s "
						+ "%(progress.total_bytes_estimate)s",
				// only "not live": a refusal then means a live stream, the duration is checked after
				"--match-filter", "!is_live",
				"--max-filesize", Long.toString(settings.maxFileBytes()),
				"--ffmpeg-location", ffmpeg.toString(),
				"--write-info-json", "--write-thumbnail", "--convert-thumbnails", "jpg",
				"-o", folder.resolve("media.%(ext)s").toString(),
				"-o", "thumbnail:" + folder.resolve("cover.%(ext)s"),
				"-o", "infojson:" + folder.resolve("info")));
		if (deno != null) {
			String runtime = deno.getFileName().toString().startsWith("bun") ? "bun" : "deno";
			command.addAll(List.of("--js-runtimes", runtime + ":" + deno));
		}
		if (audioOnly) {
			command.addAll(List.of("-f", "ba[ext=m4a][abr<=?160]/ba[ext=m4a]/ba/b", "-x", "--audio-format", "m4a"));
		} else {
			command.addAll(List.of("-f", videoFormat(settings.maxHeight(), settings.maxVideoKbps()),
					"--merge-output-format", "mp4", "--remux-video", "mp4"));
		}
		if (!settings.proxy().isBlank()) {
			command.addAll(List.of("--proxy", settings.proxy()));
		}
		if (!settings.cookiesFile().isBlank() && Files.isRegularFile(Path.of(settings.cookiesFile()))) {
			command.addAll(List.of("--cookies", settings.cookiesFile()));
		}
		command.add("--");
		command.add(target);

		Processes.Result result = Processes.run(command, 3 * 3600, line -> {
			if (progress != null && line.startsWith("ACP ")) {
				String[] parts = line.split(" ");
				if (parts.length == 4) {
					double done = number(parts[1]);
					double total = Math.max(number(parts[2]), number(parts[3]));
					if (done > 0 && total > 0) {
						progress.accept(Math.min(1.0, done / total));
					}
				}
			}
		});
		if (!result.ok() || result.tail().contains("does not pass filter")) {
			if (result.tail().contains("does not pass filter") || result.tail().toLowerCase().contains("is live")) {
				throw new LiveException();
			}
			throw new IOException(explain(result.tail()));
		}
		Path media = null;
		Path thumbnail = null;
		Path info = null;
		try (Stream<Path> files = Files.list(folder)) {
			for (Path file : files.toList()) {
				String name = file.getFileName().toString();
				if (name.startsWith("media.") && !name.endsWith(".part") && !name.endsWith(".ytdl")) {
					media = file;
				} else if (name.startsWith("cover.") && name.endsWith(".jpg")) {
					thumbnail = file;
				} else if (name.startsWith("info") && name.endsWith(".json")) {
					info = file;
				}
			}
		}
		if (media == null || Files.size(media) == 0) {
			throw new IOException("yt-dlp produced no file");
		}
		JsonObject json = new JsonObject();
		if (info != null && Files.size(info) < (16 << 20)) {
			try {
				json = JsonParser.parseString(Files.readString(info)).getAsJsonObject();
			} catch (RuntimeException ignored) {
				// metadata is optional
			}
		}
		return new Result(media, thumbnail, json);
	}

	/**
	 * Smallest-file choices first: H.264 within the height and bitrate cap with AAC of at most 128 kbit/s, then any
	 * codec within the caps, then the caps relaxed one by one, so something always plays. What players download is
	 * the bitrate times what they watch, so the cap matters more than the resolution.
	 */
	static String videoFormat(int height, int kbps) {
		String h = "[height<=" + height + "]";
		String rate = kbps > 0 ? "[tbr<=?" + kbps + "]" : "";
		String smallAudio = "ba[ext=m4a][abr<=?160]";
		return String.join("/",
				"bv*" + h + "[vcodec^=avc1]" + rate + "+" + smallAudio,
				"bv*" + h + "[vcodec^=avc1]" + rate + "+ba",
				"bv*" + h + rate + "+" + smallAudio,
				"bv*" + h + rate + "+ba",
				"bv*" + h + "[vcodec^=avc1]+ba[ext=m4a]",
				"b" + h,
				"bv*" + h + "+ba",
				"b");
	}

	private static double number(String value) {
		try {
			return Double.parseDouble(value);
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	/** Turns yt-dlp's last words into something an admin can act on. */
	private static String explain(String tail) {
		String text = tail.toLowerCase();
		if (text.contains("sign in to confirm") || text.contains("confirm you") && text.contains("bot")) {
			return "YouTube asks to sign in: set sources.cookies-file or sources.proxy";
		}
		if (text.contains("video unavailable") || text.contains("private video")) {
			return "the video is unavailable or private";
		}
		if (text.contains("does not pass filter")) {
			return "it is a live stream or longer than sources.max-duration-minutes";
		}
		if (text.contains("file is larger than max-filesize")) {
			return "the file is larger than sources.max-file-mb";
		}
		if (text.contains("geo") && text.contains("restrict") || text.contains("not available in your country")) {
			return "not available in the server's country: set sources.proxy";
		}
		if (text.contains("timed out") || text.contains("connection") && text.contains("error")) {
			return "the server can't reach the site: check sources.proxy";
		}
		return "yt-dlp: " + Ffmpeg.lastLine(tail);
	}
}
