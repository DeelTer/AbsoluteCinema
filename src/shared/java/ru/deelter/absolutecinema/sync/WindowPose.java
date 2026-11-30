package ru.deelter.absolutecinema.sync;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/** Where a player put their own window: center, facing, size, and whether others may see it. */
public record WindowPose(double x, double y, double z, float yaw, float pitch, float width, float height,
                         boolean shared) {

	public void write(DataOutput out) throws IOException {
		out.writeDouble(x);
		out.writeDouble(y);
		out.writeDouble(z);
		out.writeFloat(yaw);
		out.writeFloat(pitch);
		out.writeFloat(width);
		out.writeFloat(height);
		out.writeBoolean(shared);
	}

	public static WindowPose read(DataInput in) throws IOException {
		WindowPose pose = new WindowPose(in.readDouble(), in.readDouble(), in.readDouble(), in.readFloat(),
				in.readFloat(), in.readFloat(), in.readFloat(), in.readBoolean());
		if (!Wire.finite(pose.x, pose.y, pose.z, pose.yaw, pose.pitch, pose.width, pose.height)) {
			throw new IOException("Window pose with a non-finite number");
		}
		return pose;
	}
}
