package ru.deelter.absolutecinema.sync;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyncMathTest {

	private static final long MS = 1_000_000L;

	@Test
	void clockSyncCancelsSymmetricLatency() {
		ClockSync clock = new ClockSync(8);
		long serverAhead = 5_000 * MS;
		// 150 ms round trip, symmetric
		clock.addSample(0, serverAhead + 75 * MS, 150 * MS);
		assertEquals(serverAhead + 1000 * MS, clock.toServer(1000 * MS));
	}

	@Test
	void clockSyncIgnoresQueuedSamples() {
		ClockSync clock = new ClockSync(8);
		long offset = 2_000 * MS;
		for (int i = 0; i < 5; i++) {
			long t0 = i * 1000 * MS;
			clock.addSample(t0, t0 + 20 * MS + offset, t0 + 40 * MS);
		}
		// two delayed probes, the reply sat in a queue for 900 ms
		clock.addSample(9000 * MS, 9000 * MS + 20 * MS + offset, 9940 * MS);
		clock.addSample(10000 * MS, 10000 * MS + 20 * MS + offset, 10940 * MS);
		long error = Math.abs(clock.toServer(0) - offset);
		assertTrue(error < 5 * MS, "error " + error / MS + " ms");
	}

	@Test
	void timelineAdvancesAndWraps() {
		Timeline t = new Timeline(0, 1000 * MS, 1.0, false, 10_000 * MS, true);
		assertEquals(4000 * MS, t.positionAt(5000 * MS));
		assertEquals(1000 * MS, t.positionAt(12_000 * MS));
		Timeline paused = t.withPaused(true, 3000 * MS);
		assertEquals(2000 * MS, paused.positionAt(99_000 * MS));
	}

	@Test
	void driftUsesRateBeforeSeek() {
		DriftCorrector d = DriftCorrector.defaults();
		assertEquals(new DriftCorrector.Rate(1.0), d.decide(1000 * MS, 1050 * MS, false));
		DriftCorrector.Action behind = d.decide(1500 * MS, 1000 * MS, false);
		assertInstanceOf(DriftCorrector.Rate.class, behind);
		assertTrue(((DriftCorrector.Rate) behind).rate() > 1.0);
		assertInstanceOf(DriftCorrector.Seek.class, d.decide(10_000 * MS, 1000 * MS, false));
	}
}
