package ru.deelter.absolutecinema.client.media;

import java.util.concurrent.TimeUnit;

public final class DownloadPacing {
	public static final DownloadPacing INSTANCE = new DownloadPacing();

	private long nextLimitedRead;
	private long lastRead;
	private long baseline;
	private int highSamples;
	private double pingFactor = 1;

	public synchronized void reset() {
		baseline = 0;
		highSamples = 0;
		pingFactor = 1;
		lastRead = 0;
		nextLimitedRead = 0;
	}

	public synchronized void samplePing(long rtt, long now) {
		lastRtt = rtt;
		if (rtt <= 0 || rtt > TimeUnit.SECONDS.toNanos(15)) return;
		boolean idle = lastRead == 0 || now - lastRead > TimeUnit.SECONDS.toNanos(4);
		if (baseline == 0 || rtt < baseline) baseline = rtt;
		else if (idle) baseline += (rtt - baseline) / 16;
		if (!idle && rtt - baseline > TimeUnit.MILLISECONDS.toNanos(30)) {
			if (++highSamples >= 3) {
				pingFactor = Math.max(0.25, pingFactor * 0.8);
				highSamples = 0;
			}
		} else {
			highSamples = 0;
			if (idle || rtt - baseline < TimeUnit.MILLISECONDS.toNanos(15))
				pingFactor = Math.min(1, pingFactor + 0.05);
		}
	}

	static double target(long total, long duration, long position, long playhead, int bufferSeconds) {
		if (total <= 0 || duration <= 0) return 400 * 1024;
		double bitrate = total / (duration / 1e9);
		double aheadSeconds = (position - playhead) / bitrate;
		return bitrate * (aheadSeconds < Math.min(10, bufferSeconds / 2.0) ? 3 : 1.4);
	}

	synchronized double rate(double target, long limit) {
		return rate(target, limit, 0);
	}

	/**
	 * @param floor never slower than this (bytes/s) whatever the ping says, so playback can't run dry; the
	 *              player's own limit still wins
	 */
	synchronized double rate(double target, long limit, double floor) {
		double paced = Math.max(floor, (limit > 0 ? Math.min(limit, target) : target) * pingFactor);
		return Math.max(4096, limit > 0 ? Math.min(limit, paced) : paced);
	}

	/**
	 * When little is buffered, a bit above the bitrate: a ping that stays high for reasons of its own (another
	 * program, weak Wi-Fi) must not slow the download below playback until the picture stops.
	 */
	static double floor(long total, long duration, long position, long playhead) {
		if (total <= 0 || duration <= 0) {
			return 0;
		}
		double bitrate = total / (duration / 1e9);
		return (position - playhead) / bitrate < 15 ? bitrate * 1.1 : 0;
	}

	/** Bytes the cinema read off the network since the last report, for the debug log. */
	private long bytesSinceReport;
	private long lastRtt;

	/** Every few seconds in debug mode: rate, ping and how far the pacing backed off. */
	public synchronized String report(double seconds) {
		String line = String.format(java.util.Locale.ROOT, "network: %d KB/s by the cinema, ping %d ms (calm %d ms), pace %.0f %%",
				Math.round(bytesSinceReport / 1024.0 / Math.max(0.1, seconds)), lastRtt / 1_000_000,
				baseline / 1_000_000, pingFactor * 100);
		bytesSinceReport = 0;
		return line;
	}

	synchronized long reserveGlobal(long now, int bytes, long limit) {
		bytesSinceReport += bytes;
		lastRead = now;
		if (limit <= 0) {
			nextLimitedRead = now;
			return 0;
		}
		long wait = nextLimitedRead == 0 ? 0 : Math.max(0, nextLimitedRead - now);
		nextLimitedRead = now + wait + bytes * 1_000_000_000L / limit;
		return wait;
	}

	/** Audio and video decoders can read the entire same muxed range independently. */
	static final class Reader {
		private long next;

		long reserve(long now, int bytes, double rate) {
			long wait = next == 0 ? 0 : Math.max(0, next - now);
			next = now + wait + (long) (bytes * 1e9 / rate);
			return wait;
		}
	}
}
