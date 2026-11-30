package ru.deelter.absolutecinema.plugin.relay;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Runs a tool with a deadline, reads its output line by line, and always kills it and what it started. */
final class Processes {

	private Processes() {
	}

	/** What a finished run left: exit code and its last lines, for the log. */
	record Result(int exitCode, String tail) {
		boolean ok() {
			return exitCode == 0;
		}
	}

	static Result run(List<String> command, long timeoutSeconds, Consumer<String> lines) throws IOException {
		Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
		Deque<String> tail = new ArrayDeque<>();
		try {
			Thread reader = Thread.ofVirtual().start(() -> {
				try (BufferedReader in = new BufferedReader(
						new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
					for (String line; (line = in.readLine()) != null; ) {
						synchronized (tail) {
							tail.addLast(line);
							while (tail.size() > 12) {
								tail.removeFirst();
							}
						}
						if (lines != null) {
							lines.accept(line);
						}
					}
				} catch (IOException ignored) {
					// the process went away
				}
			});
			if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
				throw new IOException(command.getFirst() + " took longer than " + timeoutSeconds + " s");
			}
			reader.join(TimeUnit.SECONDS.toMillis(5));
			synchronized (tail) {
				return new Result(process.exitValue(), String.join("\n", tail));
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted", e);
		} finally {
			process.descendants().forEach(ProcessHandle::destroyForcibly);
			process.destroyForcibly();
		}
	}
}
