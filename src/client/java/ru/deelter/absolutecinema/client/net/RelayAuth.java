package ru.deelter.absolutecinema.client.net;

import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.List;

/**
 * The relay token the server gave this player. Sent with every request to the relay, so it lets the player in
 * even when their downloads leave from another address than their game (a VPN, a provider's address pool).
 * Only the relay gets it: a request anywhere else (a build's site, a direct source) goes without.
 */
public final class RelayAuth {

	public static final String HEADER = "X-Cinema-Token";
	private static volatile String token = "";
	private static volatile URI relay;

	private RelayAuth() {
	}

	static void set(String value) {
		token = value == null ? "" : value;
	}

	/** Where the relay is, or null: the token goes to that host and port only. */
	static void relay(URI address) {
		relay = address;
	}

	public static void apply(HttpURLConnection connection) {
		String value = tokenFor(connection.getURL());
		if (!value.isEmpty()) {
			connection.setRequestProperty(HEADER, value);
		}
	}

	/** FFmpeg's option for the same header, for an input it reads over HTTP itself. */
	public static List<String> ffmpegHeaders(String input) {
		String value;
		try {
			value = tokenFor(URI.create(input).toURL());
		} catch (IllegalArgumentException | java.net.MalformedURLException e) {
			value = "";
		}
		return value.isEmpty() ? List.of() : List.of("-headers", HEADER + ": " + value + "\r\n");
	}

	/** Whether the server handed out a token, for the log. */
	static boolean present() {
		return !token.isEmpty();
	}

	private static String tokenFor(URL url) {
		String value = token;
		URI target = relay;
		if (value.isEmpty() || target == null || url == null || url.getHost() == null) {
			return "";
		}
		int port = url.getPort() < 0 ? url.getDefaultPort() : url.getPort();
		return url.getHost().equalsIgnoreCase(target.getHost()) && port == target.getPort() ? value : "";
	}
}
