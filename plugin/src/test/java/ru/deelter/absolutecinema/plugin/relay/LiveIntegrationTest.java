package ru.deelter.absolutecinema.plugin.relay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.LoggerFactory;
import ru.deelter.absolutecinema.plugin.tools.Tool;
import ru.deelter.absolutecinema.plugin.tools.ToolManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A real 24/7 YouTube live: the importer must see it is live, and the relay must cut it into segments. */
@EnabledIfSystemProperty(named = "cinema.network", matches = "true")
class LiveIntegrationTest {

	@Test
	void relaysALiveStream() throws Exception {
		Path data = Path.of("build/network-test").toAbsolutePath();
		Path relay = data.resolve("relay");
		ToolManager tools = new ToolManager(LoggerFactory.getLogger("tools"), data, relay.resolve("natives"));
		tools.prepare(new ToolManager.Settings(true, 24, List.of("https://github.com"), new EnumMap<>(Tool.class),
				List.of(), ""), false).get(15, TimeUnit.MINUTES);
		ImportSettings settings = new ImportSettings(true, System.getProperty("cinema.proxy", ""), "", 480, 600,
				256L << 20, "youtube", 1, 1, 480, 1200, 30);
		MediaSource source = MediaSource.parse(System.getProperty("cinema.live", "https://www.youtube.com/watch?v=jfKfPfyJRdk"), true);
		try (MediaImporter importer = new MediaImporter(LoggerFactory.getLogger("import"), tools,
				new MediaLibrary(relay.resolve("media"), 2048L << 20), Set::of, settings)) {
			Exception error = assertThrows(Exception.class, () -> importer.load(source, null).get(3, TimeUnit.MINUTES));
			assertTrue(MediaImporter.isLive(error), "not seen as live: " + error);
		}
		try (LiveStreams lives = new LiveStreams(LoggerFactory.getLogger("live"), tools, relay)) {
			MediaEntry entry = lives.start(source, UUID.randomUUID(), settings, key -> { })
					.get(90, TimeUnit.SECONDS);
			System.out.println(entry);
			Path playlist = relay.resolve(entry.file());
			String text = Files.readString(playlist);
			System.out.println(text);
			assertTrue(text.contains("seg-") && text.contains("#EXTINF"));
			// the way a player reads it: through the relay, from the live edge, with the mod's own arguments
			try (MediaRelay server = new MediaRelay(relay, 0)) {
				String url = "http://127.0.0.1:" + server.port() + "/" + entry.file();
				Process client = new ProcessBuilder(tools.require(Tool.FFMPEG).toString(), "-nostdin", "-loglevel",
						"error", "-protocol_whitelist", "http,tcp", "-reconnect", "1", "-reconnect_streamed", "1",
						"-live_start_index", "-3", "-i", url, "-frames:v", "30", "-f", "null", "-")
						.redirectErrorStream(true).start();
				String output = new String(client.getInputStream().readAllBytes());
				assertTrue(client.waitFor(60, TimeUnit.SECONDS), "player did not finish");
				System.out.println("player exit " + client.exitValue() + " " + output);
				assertTrue(client.exitValue() == 0, output);
			}
		}
		tools.close();
	}
}
