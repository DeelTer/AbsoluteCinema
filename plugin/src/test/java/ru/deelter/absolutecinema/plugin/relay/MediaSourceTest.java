package ru.deelter.absolutecinema.plugin.relay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MediaSourceTest {

	private static final String ID = "jNQXAC9IVRw";

	@Test
	void youtubeLinksGiveOneCanonicalAddress() {
		for (String value : new String[]{ID, "https://youtu.be/" + ID + "?t=3", "https://www.youtube.com/watch?t=3&v=" + ID,
				"https://youtube.com/shorts/" + ID, "https://m.youtube.com/watch?v=" + ID}) {
			MediaSource source = MediaSource.parse(value, false);
			assertEquals(MediaSource.Kind.YOUTUBE, source.kind(), value);
			assertEquals("https://www.youtube.com/watch?v=" + ID, source.target());
			assertTrue(source.key().matches("[a-z0-9-]+"));
		}
	}

	@Test
	void musicSites() {
		MediaSource sc = MediaSource.parse("https://soundcloud.com/artist/track-name?si=1", false);
		assertEquals(MediaSource.Kind.SOUNDCLOUD, sc.kind());
		assertEquals("https://soundcloud.com/artist/track-name", sc.target());
		assertTrue(sc.audioOnly());

		MediaSource ym = MediaSource.parse("https://music.yandex.ru/album/123/track/456", false);
		assertEquals(MediaSource.Kind.YANDEX_MUSIC, ym.kind());
		assertEquals("https://music.yandex.ru/album/123/track/456", ym.target());

		MediaSource sp = MediaSource.parse("https://open.spotify.com/intl-de/track/4cOdK2wGLETKBW3PvgPWqT?si=x", false);
		assertEquals(MediaSource.Kind.SPOTIFY, sp.kind());
		assertEquals("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT", sp.target());
	}

	@Test
	void russianVideoSites() {
		assertEquals(MediaSource.Kind.RUTUBE,
				MediaSource.parse("https://rutube.ru/video/0123456789abcdef0123456789abcdef/", false).kind());
		assertEquals("https://vk.com/video-123_456",
				MediaSource.parse("https://vkvideo.ru/video-123_456", false).target());
	}

	@Test
	void textSearchesYoutube() {
		MediaSource search = MediaSource.parse("rick astley never gonna", false);
		assertEquals(MediaSource.Kind.YOUTUBE_SEARCH, search.kind());
		assertEquals("ytsearch1:rick astley never gonna", search.target());
	}

	@Test
	void rejectsWhatIsNotMedia() {
		assertNull(MediaSource.parse("", true));
		assertNull(MediaSource.parse("https://example.com/watch?v=" + ID, false));
		assertNull(MediaSource.parse("https://youtube.com@localhost/watch?v=" + ID, true));
		assertNull(MediaSource.parse("file:///etc/passwd", true));
		assertNull(MediaSource.parse("ftp://host/a.mp4", true));
		assertNull(MediaSource.parse("file:../config.yml", true));
		assertEquals(MediaSource.Kind.DIRECT, MediaSource.parse("https://example.com/a.mp4", true).kind());
		assertEquals(MediaSource.Kind.LOCAL, MediaSource.parse("file:trailer.mp4", false).kind());
	}
}
