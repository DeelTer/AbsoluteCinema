package ru.deelter.absolutecinema.sync;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MediaInfoTest {

	private static final MediaInfo DUBBED = new MediaInfo("media/yt-abc.mp4", false, "Title", "Artist", "", 60_000_000_000L,
			"YouTube", false, "en-us", List.of("ru", "de"));

	@Test
	void languagesTravelAtTheEnd() throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		DUBBED.write(new DataOutputStream(bytes));
		assertEquals(DUBBED, MediaInfo.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))));
	}

	@Test
	void anOlderServerSendsNone() throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		DataOutputStream out = new DataOutputStream(bytes);
		// what protocol 7 wrote
		for (String text : new String[]{"media/yt-abc.mp4"}) {
			Wire.writeString(out, text);
		}
		out.writeBoolean(false);
		Wire.writeString(out, "Title");
		Wire.writeString(out, "Artist");
		Wire.writeString(out, "");
		out.writeLong(1);
		Wire.writeString(out, "YouTube");
		out.writeBoolean(false);
		MediaInfo read = MediaInfo.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
		assertEquals("", read.language());
		assertTrue(read.tracks().isEmpty());
	}

	@Test
	void wantedLanguageFindsItsTrack() {
		assertEquals("ru", DUBBED.trackFor("ru"));
		assertNull(DUBBED.trackFor("en"), "the original already speaks it");
		assertNull(DUBBED.trackFor("fr"), "missing: the original plays");
		assertNull(DUBBED.trackFor(null));
		assertEquals("media/yt-abc--ru.m4a", MediaInfo.trackFile(DUBBED.file(), "ru"));
		assertTrue(MediaInfo.safePath(MediaInfo.trackFile(DUBBED.file(), "zh-hans")));
		assertFalse(MediaInfo.safeLanguage("../x"));
	}
}
