package ru.deelter.absolutecinema.client.media;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Every FFmpeg the mod starts. A child process outlives the game when the game is killed or crashes, so they are
 * all destroyed by a shutdown hook too, not only when a screen closes them.
 */
final class Processes {

	private static final Set<Process> RUNNING = ConcurrentHashMap.newKeySet();

	static {
		Runtime.getRuntime().addShutdownHook(new Thread(Processes::killAll, "cinema-ffmpeg-cleanup"));
	}

	private Processes() {
	}

	static Process start(List<String> command) throws IOException {
		Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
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
