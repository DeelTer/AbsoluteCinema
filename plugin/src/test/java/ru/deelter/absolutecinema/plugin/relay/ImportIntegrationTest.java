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
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Installs the real tools and imports a real 19 second video. Needs the internet, so it only runs with
 * {@code -Dcinema.network=true}. The folder is kept in {@code build/network-test} to reuse the downloads.
 */
@EnabledIfSystemProperty(named = "cinema.network", matches = "true")
class ImportIntegrationTest {

	@Test
	void installsToolsAndImportsYoutube() throws Exception {
		Path data = Path.of("build/network-test").toAbsolutePath();
		Path relay = data.resolve("relay");
		ToolManager tools = new ToolManager(LoggerFactory.getLogger("tools"), data, relay.resolve("natives"));
		tools.prepare(new ToolManager.Settings(true, 24, List.of("https://github.com"), new EnumMap<>(Tool.class),
				List.of(), ""), false).get(15, TimeUnit.MINUTES);
		for (Tool tool : Tool.values()) {
			System.out.println(tool + ": " + tools.status(tool));
		}
		assertTrue(tools.status(Tool.FFMPEG).ready(), tools.status(Tool.FFMPEG).problem());
		assertTrue(tools.status(Tool.YT_DLP).ready(), tools.status(Tool.YT_DLP).problem());

		MediaLibrary library = new MediaLibrary(relay.resolve("media"), 2048L << 20);
		ImportSettings settings = new ImportSettings(true, System.getProperty("cinema.proxy", ""), "", 360, 600,
				256L << 20, "youtube", 1, 1, 480, 1200, 30);
		try (MediaImporter importer = new MediaImporter(LoggerFactory.getLogger("import"), tools, library, Set::of,
				settings)) {
			MediaSource source = MediaSource.parse(System.getProperty("cinema.url", "https://youtu.be/jNQXAC9IVRw"), true);
			library.remove(source.key());
			MediaEntry entry = importer.load(source, (status, progress) ->
					System.out.println(status + " " + Math.round(progress * 100) + "%")).get(10, TimeUnit.MINUTES);
			System.out.println(entry);
			assertTrue(Files.size(relay.resolve(entry.file())) > 10_000);
			assertTrue(entry.durationNanos() > 10_000_000_000L);
		}
		tools.close();
	}
}
