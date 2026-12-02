package ru.deelter.absolutecinema.plugin.relay;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AudioLanguagesTest {

	/** The shape yt-dlp describes a dubbed YouTube video in (formats trimmed). */
	private static final JsonObject DUBBED = JsonParser.parseString("""
			{"language": "en-US", "formats": [
			 {"format_id": "233-15", "protocol": "m3u8_native", "ext": "mp4", "vcodec": "none", "acodec": "mp4a.40.5", "language": "ru"},
			 {"format_id": "139-14", "protocol": "https", "ext": "m4a", "vcodec": "none", "acodec": "mp4a.40.5", "abr": 48.8, "language": "ru"},
			 {"format_id": "251-1", "protocol": "https", "ext": "webm", "vcodec": "none", "acodec": "opus", "abr": 126.3, "language": "ru"},
			 {"format_id": "140-14", "protocol": "https", "ext": "m4a", "vcodec": "none", "acodec": "mp4a.40.2", "abr": 129.5, "language": "ru"},
			 {"format_id": "140-3", "protocol": "https", "ext": "m4a", "vcodec": "none", "acodec": "mp4a.40.2", "abr": 129.5, "language": "de"},
			 {"format_id": "140-23", "protocol": "https", "ext": "m4a", "vcodec": "none", "acodec": "mp4a.40.2", "abr": 129.5, "language": "en-US", "language_preference": 10},
			 {"format_id": "137", "protocol": "https", "ext": "mp4", "vcodec": "avc1", "acodec": "none"}
			]}""").getAsJsonObject();

	@Test
	void theOriginalIsWhatYouTubeMarks() {
		assertEquals("en-us", YtDlp.originalLanguage(DUBBED));
	}

	@Test
	void picksM4aWithinTheCapAndSkipsTheOriginal() {
		Map<String, String> picked = YtDlp.pickAudio(DUBBED, List.of("ru", "en", "fr"), "en-us");
		assertEquals(Map.of("ru", "140-14"), picked);
	}

	@Test
	void noDubsNothingPicked() {
		JsonObject plain = JsonParser.parseString("""
				{"language": "ru", "formats": [{"format_id": "140", "protocol": "https", "ext": "m4a", "vcodec": "none",
				 "acodec": "mp4a.40.2", "abr": 129.5}]}""").getAsJsonObject();
		assertEquals("ru", YtDlp.originalLanguage(plain));
		assertTrue(YtDlp.pickAudio(plain, List.of("ru", "en"), "ru").isEmpty());
	}
}
