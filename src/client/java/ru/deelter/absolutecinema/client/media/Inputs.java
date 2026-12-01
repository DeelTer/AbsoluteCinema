package ru.deelter.absolutecinema.client.media;

import java.util.List;
import java.util.Locale;

/** How FFmpeg is told what to read and from where. */
final class Inputs {

	private Inputs() {
	}

	/** @param startNanos where to start; negative for a live stream, which starts three segments before its end */
	static List<String> args(String input, long startNanos) {
		if (startNanos < 0) {
			// a live stream is read from the relay by FFmpeg itself: it carries the token too
			List<String> live = new java.util.ArrayList<>(List.of("-protocol_whitelist", "http,tcp", "-reconnect", "1",
					"-reconnect_streamed", "1", "-reconnect_delay_max", "4", "-live_start_index", "-3"));
			live.addAll(ru.deelter.absolutecinema.client.net.RelayAuth.ffmpegHeaders(input));
			live.addAll(List.of("-i", input));
			return live;
		}
		String seconds = String.format(Locale.ROOT, "%.3f", Math.max(0, startNanos) / 1e9);
		boolean http = input.startsWith("http://");
		// only the relay (plain http) or a local file: nothing else may be opened
		String protocols = http ? "http,tcp" : "file";
		if (http) {
			List<String> args = new java.util.ArrayList<>(List.of("-protocol_whitelist", protocols, "-reconnect", "1",
					"-reconnect_streamed", "1", "-reconnect_delay_max", "4", "-ss", seconds));
			// read from the relay itself (not through the local stream): it wants the token
			args.addAll(ru.deelter.absolutecinema.client.net.RelayAuth.ffmpegHeaders(input));
			args.addAll(List.of("-i", input));
			return args;
		}
		return List.of("-protocol_whitelist", protocols, "-ss", seconds, "-i", input);
	}
}
