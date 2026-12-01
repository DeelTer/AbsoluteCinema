package ru.deelter.absolutecinema.client.media;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Every FFmpeg the mod starts. A child process outlives the game when the game is killed or crashes, so they are
 * all destroyed by a shutdown hook too, not only when a screen closes them.
 */
public final class Processes {

	private static final Set<Process> RUNNING = ConcurrentHashMap.newKeySet();

	static {
		Runtime.getRuntime().addShutdownHook(new Thread(Processes::killAll, "cinema-ffmpeg-cleanup"));
	}

	private Processes() {
	}

	/** FFmpeg processes alive right now, for the debug snapshot. */
	public static int running() {
		RUNNING.removeIf(process -> !process.isAlive());
		return RUNNING.size();
	}

	static Process start(List<String> command) throws IOException {
		boolean debug = ru.deelter.absolutecinema.client.Debug.on();
		ProcessBuilder builder = new ProcessBuilder(command);
		if (!debug) {
			builder.redirectError(ProcessBuilder.Redirect.DISCARD);
		}
		Process process = builder.start();
		if (debug) {
			long pid = process.pid();
			ru.deelter.absolutecinema.client.Debug.log("ffmpeg {} started: {}", pid, String.join(" ", command));
			// FFmpeg's own words on what went wrong, line by line
			Thread.ofVirtual().start(() -> {
				try (var in = new java.io.BufferedReader(new java.io.InputStreamReader(process.getErrorStream()))) {
					for (String line; (line = in.readLine()) != null; ) {
						ru.deelter.absolutecinema.client.Debug.log("ffmpeg {}: {}", pid, line);
					}
				} catch (IOException ignored) {
					// it exited
				}
				ru.deelter.absolutecinema.client.Debug.log("ffmpeg {} exited", pid);
			});
		}
		// no onExit() callback: it runs on the JVM's "process reaper" thread, whose tiny stack the game's error
		// handler overflows, killing that thread for every process after; finished ones are dropped here instead
		RUNNING.removeIf(running -> !running.isAlive());
		RUNNING.add(process);
		return process;
	}

	static void kill(Process process) {
		process.descendants().forEach(ProcessHandle::destroyForcibly);
		process.destroyForcibly();
		RUNNING.remove(process);
	}

	static void killAll() {
		for (Process process : RUNNING) {
			kill(process);
		}
	}
}
