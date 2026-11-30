package ru.deelter.absolutecinema.plugin.relay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MediaRelayTest {

	@TempDir
	Path root;

	@Test
	void servesRangesAndNothingElse() throws Exception {
		try (MediaRelay relay = new MediaRelay(root, 0); HttpClient http = HttpClient.newHttpClient()) {
			Files.writeString(root.resolve("media/demo.mp4"), "0123456789");
			Files.writeString(root.resolve("config.yml"), "secret");
			Files.writeString(root.resolve("natives/windows-x64.zip"), "not the pinned archive");
			URI base = URI.create("http://127.0.0.1:" + relay.port());
			check(http, base, "/media/demo.mp4", "", 200, "0123456789");
			check(http, base, "/media/demo.mp4", "bytes=2-5", 206, "2345");
			check(http, base, "/media/demo.mp4", "bytes=-3", 206, "789");
			check(http, base, "/media/demo.mp4", "bytes=10-", 416, "");
			check(http, base, "/media/absent.mp4", "", 404, "");
			check(http, base, "/config.yml", "", 404, "");
			check(http, base, "/media/../config.yml", "", 404, "");
			check(http, base, "/natives/windows-x64.zip", "", 404, "");
		}
	}

	private static void check(HttpClient http, URI base, String path, String range, int status, String body)
			throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path));
		if (!range.isEmpty()) {
			request.header("Range", range);
		}
		HttpResponse<String> result = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
		assertEquals(status, result.statusCode(), path + " " + range);
		assertEquals(body, result.body(), path + " " + range);
	}
}
