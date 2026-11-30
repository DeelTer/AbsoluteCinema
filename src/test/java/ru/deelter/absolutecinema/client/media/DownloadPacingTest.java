package ru.deelter.absolutecinema.client.media;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DownloadPacingTest {
	@Test void pacingFollowsAvailableBuffer() {
		assertEquals(300000, DownloadPacing.target(10000000, 100000000000L, 0, 0, 90), 1);
		assertEquals(140000, DownloadPacing.target(10000000, 100000000000L, 1000000, 0, 90), 1);
		assertEquals(300000, DownloadPacing.target(10000000, 100000000000L, 1000000, 900000, 90), 1);
	}

	@Test void independentDecoderReadsRespectCombinedManualCap() {
		var audio = new DownloadPacing.Reader();
		var video = new DownloadPacing.Reader();
		var pacing = new DownloadPacing();
		long now = 1000000000;
		assertEquals(0, audio.reserve(now, 8000, 80000));
		assertEquals(0, video.reserve(now, 8000, 80000));
		assertEquals(100000000, audio.reserve(now, 8000, 80000));
		assertEquals(0, pacing.reserveGlobal(now, 8000, 125000));
		assertEquals(64000000, pacing.reserveGlobal(now, 8000, 125000));
	}

	@Test void sustainedLatencyReducesRateAndRecoveryIsGradual() {
		var pacing = new DownloadPacing();
		long now = 1000000000;
		pacing.samplePing(20000000, now);
		for (int i = 0; i < 3; i++) {
			now += 2000000000;
			pacing.reserveGlobal(now, 8000, 0);
			if (i < 2) assertEquals(100000, pacing.rate(100000, 0), 1);
			pacing.samplePing(65000000, now);
		}
		assertEquals(80000, pacing.rate(100000, 0), 1);
		pacing.samplePing(20000000, now + 1);
		assertEquals(85000, pacing.rate(100000, 0), 1);
		// little buffered: never under 1.1x the bitrate (100000 B/s here), whatever the ping
		assertEquals(110000, pacing.rate(100000, 0, DownloadPacing.floor(10000000, 100000000000L, 0, 0)), 1);
		pacing.reset();
		assertEquals(100000, pacing.rate(100000, 0), 1);
	}
}
