package ru.deelter.absolutecinema.plugin.screen;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TimeFormatTest {

	private static final long S = 1_000_000_000L;

	@Test
	void parsesAndFormats() {
		assertEquals(90 * S, TimeFormat.parse("90"));
		assertEquals(90 * S, TimeFormat.parse("1:30"));
		assertEquals(3723 * S, TimeFormat.parse("1:02:03"));
		assertEquals(3723 * S, TimeFormat.parse("1h2m3s"));
		assertEquals(-1, TimeFormat.parse("abc"));
		assertEquals("1:30", TimeFormat.format(90 * S));
		assertEquals("1:02:03", TimeFormat.format(3723 * S));
	}
}
