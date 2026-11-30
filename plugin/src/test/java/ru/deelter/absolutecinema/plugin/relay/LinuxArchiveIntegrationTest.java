package ru.deelter.absolutecinema.plugin.relay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import ru.deelter.absolutecinema.plugin.tools.Archives;
import ru.deelter.absolutecinema.plugin.tools.Downloader;
import ru.deelter.absolutecinema.sync.NativeBundle;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pinned Linux archive unpacks with the Java tar.xz reader, on any OS. Needs the internet. */
@EnabledIfSystemProperty(named = "cinema.network", matches = "true")
class LinuxArchiveIntegrationTest {

	@Test
	void unpacksLinuxFfmpegWithoutSystemTar() throws Exception {
		NativeBundle bundle = NativeBundle.forPlatform("linux-x64");
		Path dir = Path.of("build/network-test/relay/natives").toAbsolutePath();
		Path archive = dir.resolve(bundle.archive());
		if (!Files.isRegularFile(archive)) {
			new Downloader().download(List.of(bundle.url()), archive, bundle.sha256(), 512L << 20, null);
		}
		Path out = Path.of("build/network-test/linux-ffmpeg").toAbsolutePath();
		Archives.extract(archive, bundle.member(), out);
		byte[] head = Files.readAllBytes(out).length > 4 ? java.util.Arrays.copyOf(Files.readAllBytes(out), 4) : new byte[0];
		// an ELF executable
		assertTrue(head[0] == 0x7F && head[1] == 'E' && head[2] == 'L' && head[3] == 'F');
		assertTrue(Files.size(out) > 10_000_000);
	}
}
