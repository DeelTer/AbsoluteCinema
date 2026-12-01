package ru.deelter.absolutecinema.plugin.relay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RelayTokenTest {

	@Test
	void aTokenLetsInWhoTheAddressCheckRefuses(@TempDir Path root) throws Exception {
		try (MediaRelay relay = new MediaRelay(root, "127.0.0.1", 0, 8)) {
			Files.writeString(root.resolve("media/clip.mp4"), "data");
			// nobody passes by address (as for a player behind WARP or a VPN), one token is valid
			relay.restrict(address -> false, 8, 0);
			relay.acceptTokens(token -> token.equals("good-token"));
			URI file = URI.create("http://127.0.0.1:" + relay.port() + "/media/clip.mp4");
			assertEquals(403, status(file, null));
			assertEquals(403, status(file, "wrong-token"));
			assertEquals(200, status(file, "good-token"));
		}
	}

	private static int status(URI uri, String token) throws Exception {
		HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
		if (token != null) {
			connection.setRequestProperty(MediaRelay.TOKEN_HEADER, token);
		}
		int code = connection.getResponseCode();
		connection.disconnect();
		return code;
	}
}
