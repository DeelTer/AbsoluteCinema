package ru.deelter.absolutecinema.client.media;

import java.util.function.LongSupplier;

/**
 * The cache's disk budget, shared by every download: {@code cacheMb} is a hard cap, not a cleanup target. Each
 * write reserves its bytes first; when the cap is reached the budget asks the cache to free what nobody uses and
 * measure again, and if there is still no room the write waits (playback then reads the relay directly).
 */
final class CacheBudget {

	private final LongSupplier limit;
	/** Frees unused files and returns the bytes left on disk. */
	private final LongSupplier freeAndMeasure;
	/** On disk at the last measure, written since, and reserved but not written yet. */
	private long measured;
	private long writtenSince;
	private long inFlight;
	private long lastFreeNanos;

	CacheBudget(LongSupplier limit, LongSupplier freeAndMeasure) {
		this.limit = limit;
		this.freeAndMeasure = freeAndMeasure;
	}

	private long used() {
		return measured + writtenSince + inFlight;
	}

	private void remeasure(long minGapNanos) {
		long now = System.nanoTime();
		if (lastFreeNanos == 0 || now - lastFreeNanos > minGapNanos) {
			lastFreeNanos = now;
			measured(freeAndMeasure.getAsLong());
		}
	}

	/**
	 * @return whether {@code bytes} may be written now; if so they count until {@link #written} or
	 * {@link #cancel} says what became of them
	 */
	synchronized boolean reserve(long bytes) {
		if (used() + bytes > limit.getAsLong()) {
			// over: free and measure, at most every half second however many writers ask
			remeasure(500_000_000L);
			if (used() + bytes > limit.getAsLong()) {
				return false;
			}
		}
		inFlight += bytes;
		return true;
	}

	/** Reserved bytes are on disk now. */
	synchronized void written(long bytes) {
		inFlight = Math.max(0, inFlight - bytes);
		writtenSince += bytes;
	}

	/** Reserved bytes were not written after all. */
	synchronized void cancel(long bytes) {
		inFlight = Math.max(0, inFlight - bytes);
	}

	/** Whether a download may go on at all: room for at least one more chunk. */
	synchronized boolean hasRoom(long chunk) {
		if (used() + chunk <= limit.getAsLong()) {
			return true;
		}
		remeasure(2_000_000_000L);
		return used() + chunk <= limit.getAsLong();
	}

	/**
	 * What is on disk now, after files were removed elsewhere. Bytes written meanwhile may be counted twice until
	 * the next measure: the budget errs on the full side, never over the cap.
	 */
	synchronized void measured(long bytes) {
		measured = bytes;
		writtenSince = 0;
	}

	synchronized long usedBytes() {
		return used();
	}
}
