package ru.deelter.absolutecinema.client.media;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class ByteRangeTest {

	@Test
	void shortRangeFromTheRightOffsetIsNotTheWholeFile() throws IOException {
		// asked from 100 on, got 100..199 of 1000: valid, but the file is not complete after it
		ByteRange range = ByteRange.of(206, "bytes 100-199/1000", 100, 100);
		assertEquals(100, range.start());
		assertEquals(199, range.end());
		assertEquals(1000, range.total());
		assertEquals(100, range.length());
		assertFalse(ByteRange.complete(range.end() + 1, range.total()));
		assertTrue(ByteRange.complete(1000, range.total()));
	}

	@Test
	void wrongOffsetOrInconsistentHeadersAreRefused() {
		assertThrows(IOException.class, () -> ByteRange.of(206, "bytes 0-199/1000", 200, 100));
		assertThrows(IOException.class, () -> ByteRange.of(206, "bytes 100-1000/1000", 901, 100));
		assertThrows(IOException.class, () -> ByteRange.of(206, "bytes 100-199/1000", 50, 100));
		assertThrows(IOException.class, () -> ByteRange.of(206, null, 100, 100));
		assertThrows(IOException.class, () -> ByteRange.of(500, null, -1, 0));
	}

	@Test
	void wholeFileAnswer() throws IOException {
		ByteRange range = ByteRange.of(200, null, 1000, 0);
		assertEquals(0, range.start());
		assertEquals(999, range.end());
		assertEquals(1000, range.total());
	}
}
