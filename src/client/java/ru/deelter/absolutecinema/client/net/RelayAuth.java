package ru.deelter.absolutecinema.client.net;

import java.net.HttpURLConnection;
import java.util.List;

/**
 * The relay token the server gave this player. Sent with every request to the relay, so it lets the player in
 * even when their downloads leave from another address than their game (a VPN, a provider's address pool).
 */
public final class RelayAuth {

	public static final String HEADER = "X-Cinema-Token";
	private static volatile String token = "";

	private RelayAuth() {
	}

	static void set(String value) {
		token = value == null ? "" : value;
	}

	public static void apply(HttpURLConnection connection) {
		String value = token;
		if (!value.isEmpty()) {
			connection.setRequestProperty(HEADER, value);
		}
	}

	/** FFmpeg's option for the same header, for inputs it reads from the relay itself (live streams). */
	public static List<String> ffmpegHeaders() {
		String value = token;
		return value.isEmpty() ? List.of() : List.of("-headers", HEADER + ": " + value + "\r\n");
	}
}
