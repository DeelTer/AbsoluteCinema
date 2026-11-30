package ru.deelter.absolutecinema.client.net;

import ru.deelter.absolutecinema.client.Debug;
import ru.deelter.absolutecinema.client.config.ClientConfig;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * An FFmpeg the player already has: the path from the config, or the first {@code ffmpeg} on PATH. Used only if
 * it really runs and says it is FFmpeg; otherwise the mod downloads its own.
 */
final class SystemFfmpeg {

	private static volatile Path found;
	private static volatile boolean searched;

	private SystemFfmpeg() {
	}

	static Path find() {
		ClientConfig config = ClientConfig.get();
		if (!config.ffmpegPath.isBlank()) {
			Path path = Path.of(config.ffmpegPath.strip());
			if (works(path)) {
				return path;
			}
			Debug.log("FFmpeg from the config does not run: {}", path);
		}
		if (!config.useSystemFfmpeg) {
			return null;
		}
		if (!searched) {
			found = search();
			searched = true;
		}
		return found;
	}

	private static Path search() {
		String name = System.getProperty("os.name").toLowerCase().contains("win") ? "ffmpeg.exe" : "ffmpeg";
		String pathVar = System.getenv("PATH");
		if (pathVar == null) {
			return null;
		}
		for (String dir : pathVar.split(File.pathSeparator)) {
			if (dir.isBlank()) {
				continue;
			}
			try {
				Path candidate = Path.of(dir.strip().replace("\"", "")).resolve(name);
				if (Files.isRegularFile(candidate) && works(candidate)) {
					return candidate.toAbsolutePath();
				}
			} catch (RuntimeException ignored) {
				// a malformed PATH entry
			}
		}
		Debug.log("no FFmpeg on PATH, the mod will download one");
		return null;
	}

	/** Runs {@code ffmpeg -version}: exit 0 and the right banner within a few seconds. */
	private static boolean works(Path path) {
		try {
			Process process = new ProcessBuilder(path.toString(), "-hide_banner", "-version")
					.redirectErrorStream(true).start();
			process.getOutputStream().close();
			byte[] head;
			try (InputStream in = process.getInputStream()) {
				head = in.readNBytes(64);
				in.transferTo(java.io.OutputStream.nullOutputStream());
			}
			if (!process.waitFor(5, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				return false;
			}
			boolean ok = process.exitValue() == 0
					&& new String(head, StandardCharsets.UTF_8).startsWith("ffmpeg version");
			Debug.log("FFmpeg at {}: {}", path, ok ? "works" : "rejected");
			return ok;
		} catch (IOException e) {
			return false;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}
}
