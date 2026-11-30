package ru.deelter.absolutecinema.test;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import ru.deelter.absolutecinema.sync.MediaInfo;
import ru.deelter.absolutecinema.sync.ScreenInfo;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.UUID;

/** The mod loads on a server and the wire records survive a round trip. */
public final class ProtocolGameTest {

	@GameTest
	public void recordsRoundTrip(GameTestHelper game) throws Exception {
		ScreenInfo screen = new ScreenInfo(UUID.randomUUID(), "hall", 1, 64, -3, 90, 0, 4, 2.25F, 30F, 1, 32, null, "", true, null, 0);
		MediaInfo media = new MediaInfo("media/yt-abc.mp4", false, "Title", "Artist", "media/yt-abc.jpg",
				123_000_000_000L, "YouTube", false);
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			screen.write(out);
			media.write(out);
		}
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
			if (!screen.equals(ScreenInfo.read(in)) || !media.equals(MediaInfo.read(in))) {
				throw new AssertionError("records changed on the wire");
			}
		}
		if (MediaInfo.safePath("media/../config.yml") || !MediaInfo.safePath(media.file())) {
			throw new AssertionError("relay path check");
		}
		game.succeed();
	}
}
