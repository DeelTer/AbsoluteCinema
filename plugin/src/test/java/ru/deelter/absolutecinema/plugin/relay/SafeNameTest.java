package ru.deelter.absolutecinema.plugin.relay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SafeNameTest {

	@Test
	void uploadedNamesBecomeServable() {
		assertEquals("moi-film.mp4", MediaLibrary.safeName("Мой Фильм.MP4"));
		assertEquals("trailer-2026-final.webm", MediaLibrary.safeName("Trailer (2026) FINAL!!.webm"));
		assertEquals("track.mp3", MediaLibrary.safeName("track.mp3"));
		assertEquals("file.ogg", MediaLibrary.safeName("★★★.ogg"));
		assertNull(MediaLibrary.safeName("notes.txt"));
		assertNull(MediaLibrary.safeName(".hidden"));
	}
}
