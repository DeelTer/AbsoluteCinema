package ru.deelter.absolutecinema.sync;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.UUID;

/**
 * A screen as the client needs it. The surface is centered at ({@code x}, {@code y}, {@code z}), its front looks
 * along {@code yaw}/{@code pitch} (Minecraft degrees), and it is {@code width} x {@code height} blocks. A curved
 * screen bends around its viewers by {@code curve} degrees from edge to edge, like a cinema screen.
 *
 * @param owner      the player who placed it, {@code null} for a screen of the server
 * @param ownerName  name shown over a player's screen
 * @param volume     0..2, 1 is normal
 * @param hearRadius blocks at which the sound fades to nothing
 * @param locked     only admins may change what it plays
 * @param mirrorOf   shows what another screen shows (a billboard's back), {@code null} for a screen of its own
 * @param goneAtNanos server clock time at which a player's screen goes away because its owner left, 0 if not
 */
public record ScreenInfo(UUID id, String name, double x, double y, double z, float yaw, float pitch,
                         float width, float height, float curve, float volume, int hearRadius, UUID owner,
                         String ownerName, boolean locked, UUID mirrorOf, long goneAtNanos) {

	public static final float MIN_SIZE = 0.25F;
	public static final float MAX_SIZE = 64F;
	public static final float MAX_CURVE = 120F;

	public boolean personal() {
		return owner != null;
	}

	public ScreenInfo withPose(double x, double y, double z, float yaw, float pitch, float width, float height) {
		return new ScreenInfo(id, name, x, y, z, yaw, pitch, width, height, curve, volume, hearRadius, owner,
				ownerName, locked, mirrorOf, goneAtNanos);
	}

	public void write(DataOutput out) throws IOException {
		Wire.writeUuid(out, id);
		Wire.writeString(out, name);
		out.writeDouble(x);
		out.writeDouble(y);
		out.writeDouble(z);
		out.writeFloat(yaw);
		out.writeFloat(pitch);
		out.writeFloat(width);
		out.writeFloat(height);
		out.writeFloat(curve);
		out.writeFloat(volume);
		out.writeInt(hearRadius);
		out.writeBoolean(locked);
		out.writeBoolean(owner != null);
		if (owner != null) {
			Wire.writeUuid(out, owner);
			Wire.writeString(out, ownerName);
		}
		out.writeBoolean(mirrorOf != null);
		if (mirrorOf != null) {
			Wire.writeUuid(out, mirrorOf);
		}
		out.writeLong(goneAtNanos);
	}

	public static ScreenInfo read(DataInput in) throws IOException {
		UUID id = Wire.readUuid(in);
		String name = Wire.readString(in);
		double x = in.readDouble();
		double y = in.readDouble();
		double z = in.readDouble();
		float yaw = in.readFloat();
		float pitch = in.readFloat();
		float width = in.readFloat();
		float height = in.readFloat();
		float curve = in.readFloat();
		float volume = in.readFloat();
		int radius = in.readInt();
		boolean locked = in.readBoolean();
		UUID owner = null;
		String ownerName = "";
		if (in.readBoolean()) {
			owner = Wire.readUuid(in);
			ownerName = Wire.readString(in);
		}
		UUID mirrorOf = in.readBoolean() ? Wire.readUuid(in) : null;
		long goneAtNanos = in.readLong();
		if (!Wire.finite(x, y, z, yaw, pitch, width, height, curve, volume)) {
			throw new IOException("Screen with a non-finite number");
		}
		return new ScreenInfo(id, name, x, y, z, yaw, pitch, clampSize(width), clampSize(height), clampCurve(curve),
				Math.clamp(volume, 0F, 2F), Math.clamp(radius, 1, 512), owner, ownerName, locked,
				id.equals(mirrorOf) ? null : mirrorOf, Math.max(0, goneAtNanos));
	}

	public static float clampSize(float size) {
		return Math.clamp(size, MIN_SIZE, MAX_SIZE);
	}

	public static float clampCurve(float curve) {
		return Math.clamp(curve, 0F, MAX_CURVE);
	}
}
