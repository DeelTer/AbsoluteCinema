package ru.deelter.absolutecinema.plugin.relay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MediaSourceLiveTest {

	@Test
	void liveChannels() {
		MediaSource twitch = MediaSource.parse("https://www.twitch.tv/SomeStreamer?ref=x", false);
		assertEquals(MediaSource.Kind.TWITCH, twitch.kind());
		assertEquals("https://www.twitch.tv/somestreamer", twitch.target());
		assertTrue(twitch.live());

		MediaSource vod = MediaSource.parse("https://www.twitch.tv/videos/123456789", false);
		assertFalse(vod.live());

		MediaSource yt = MediaSource.parse("https://www.youtube.com/@LofiGirl/live", false);
		assertEquals("https://www.youtube.com/@LofiGirl/live", yt.target());
		assertTrue(yt.live());

		assertTrue(MediaSource.parse("https://kick.com/channel", false).live());
	}
}
