package ru.deelter.absolutecinema.sync;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * Authoritative playback state of one screen, anchored in server time.
 * <p>
 * At server time {@code anchorServerNanos} the media was at {@code anchorPositionNanos} and advances at
 * {@code rate} while not paused. Any client that knows its offset to the server clock can compute the exact
 * position for "now" without trusting packet arrival time.
 */
public record Timeline(long anchorPositionNanos, long anchorServerNanos, double rate, boolean paused,
                       long durationNanos, boolean loop) {

	public static Timeline paused(long positionNanos, long serverNanos, long durationNanos, boolean loop) {
		return new Timeline(positionNanos, serverNanos, 1.0, true, durationNanos, loop);
	}

	public long positionAt(long serverNanos) {
		long pos = anchorPositionNanos;
		if (!paused) {
			// an anchor in the future is a scheduled start: until then the position holds
			pos += (long) (Math.max(0, serverNanos - anchorServerNanos) * rate);
		}
		if (durationNanos > 0) {
			pos = loop ? Math.floorMod(pos, durationNanos) : Math.min(pos, durationNanos);
		}
		return Math.max(0, pos);
	}

	/** Re-anchors at {@code serverNanos}, keeping the position continuous. */
	public Timeline withPaused(boolean paused, long serverNanos) {
		return new Timeline(positionAt(serverNanos), serverNanos, rate, paused, durationNanos, loop);
	}

	public Timeline seek(long positionNanos, long serverNanos) {
		return new Timeline(positionNanos, serverNanos, rate, paused, durationNanos, loop);
	}

	public void write(DataOutput out) throws IOException {
		out.writeLong(anchorPositionNanos);
		out.writeLong(anchorServerNanos);
		out.writeDouble(rate);
		out.writeBoolean(paused);
		out.writeLong(durationNanos);
		out.writeBoolean(loop);
	}

	public static Timeline read(DataInput in) throws IOException {
		return new Timeline(in.readLong(), in.readLong(), in.readDouble(), in.readBoolean(), in.readLong(),
				in.readBoolean());
	}
}
