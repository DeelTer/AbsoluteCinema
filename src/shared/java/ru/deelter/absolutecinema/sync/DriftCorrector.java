package ru.deelter.absolutecinema.sync;

/**
 * Decides how a client closes the gap between its playback and the server timeline.
 * <p>
 * Both Collins and DreamDisplays corrected only by seeking, and every seek on a slow link is a new request and a
 * stall, which makes the player fall further behind. Here small drift is removed by playing slightly faster or
 * slower, only large drift seeks, and seeks only land inside what is already buffered when possible.
 */
public final class DriftCorrector {

	public sealed interface Action permits None, Rate, Seek {
	}

	public record None() implements Action {
	}

	public record Rate(double rate) implements Action {
	}

	public record Seek(long positionNanos) implements Action {
	}

	private static final None NONE = new None();

	/** Below this, do nothing. */
	private final long deadZoneNanos;
	/** Above this, seek instead of changing speed. */
	private final long seekThresholdNanos;
	/** Most the speed is changed by, e.g. 0.05 for 0.95..1.05. */
	private final double maxRateDelta;
	/** Drift at which the full {@link #maxRateDelta} applies. */
	private final long fullRateDriftNanos;

	public DriftCorrector(long deadZoneNanos, long seekThresholdNanos, double maxRateDelta, long fullRateDriftNanos) {
		this.deadZoneNanos = deadZoneNanos;
		this.seekThresholdNanos = seekThresholdNanos;
		this.maxRateDelta = maxRateDelta;
		this.fullRateDriftNanos = Math.max(1, fullRateDriftNanos);
	}

	public static DriftCorrector defaults() {
		return new DriftCorrector(80_000_000L, 3_000_000_000L, 0.05, 1_000_000_000L);
	}

	/**
	 * @param targetNanos where the server says playback is now
	 * @param localNanos  where local playback is now
	 * @param paused      whether the server timeline is paused
	 */
	public Action decide(long targetNanos, long localNanos, boolean paused) {
		long drift = targetNanos - localNanos; // > 0: we are behind
		long abs = Math.abs(drift);
		if (paused) {
			return abs > deadZoneNanos ? new Seek(targetNanos) : NONE;
		}
		if (abs <= deadZoneNanos) {
			return new Rate(1.0);
		}
		if (abs >= seekThresholdNanos) {
			return new Seek(targetNanos);
		}
		double strength = Math.min(1.0, (double) (abs - deadZoneNanos) / fullRateDriftNanos);
		double delta = maxRateDelta * strength;
		return new Rate(drift > 0 ? 1.0 + delta : 1.0 - delta);
	}
}
