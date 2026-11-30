package ru.deelter.absolutecinema.sync;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

/**
 * NTP-style estimate of the offset between the local monotonic clock and the server's.
 * <p>
 * Each probe gives {@code t0} (client send), {@code ts} (server reply), {@code t1} (client receive). Assuming a
 * symmetric path, offset = ts - (t0 + t1) / 2. Collins used one sample with no RTT, so a 150 ms ping meant a
 * constant 75 ms error plus jitter of every packet. Here the samples with the smallest round trip win (queued
 * packets only ever make the trip longer), and the median of those is taken.
 */
public final class ClockSync {

	private final int window;
	private final Deque<long[]> samples = new ArrayDeque<>(); // {offset, rtt}
	private long offsetNanos;
	private long rttNanos = -1;

	public ClockSync(int window) {
		this.window = Math.max(1, window);
	}

	public synchronized void addSample(long clientSendNanos, long serverNanos, long clientReceiveNanos) {
		long rtt = clientReceiveNanos - clientSendNanos;
		if (rtt < 0) {
			return;
		}
		long offset = serverNanos - (clientSendNanos + rtt / 2);
		samples.addLast(new long[]{offset, rtt});
		while (samples.size() > window) {
			samples.removeFirst();
		}
		recompute();
	}

	private void recompute() {
		long[][] sorted = samples.toArray(long[][]::new);
		Arrays.sort(sorted, (a, b) -> Long.compare(a[1], b[1]));
		int best = Math.max(1, (sorted.length + 1) / 2);
		long[] offsets = new long[best];
		for (int i = 0; i < best; i++) {
			offsets[i] = sorted[i][0];
		}
		Arrays.sort(offsets);
		offsetNanos = offsets[best / 2];
		rttNanos = sorted[0][1];
	}

	public synchronized boolean isReady() {
		return !samples.isEmpty();
	}

	public synchronized long toServer(long localNanos) {
		return localNanos + offsetNanos;
	}

	public synchronized long rttNanos() {
		return rttNanos;
	}

	public synchronized int sampleCount() {
		return samples.size();
	}

	public synchronized void reset() {
		samples.clear();
		offsetNanos = 0;
		rttNanos = -1;
	}
}
