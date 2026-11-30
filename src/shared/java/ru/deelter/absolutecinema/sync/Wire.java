package ru.deelter.absolutecinema.sync;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.UUID;

/** Small helpers for values both sides write the same way. */
public final class Wire {

	/** Longest string either side accepts, in UTF-8 bytes as {@link DataOutput#writeUTF} counts them. */
	public static final int MAX_STRING = 512;

	private Wire() {
	}

	public static void writeUuid(DataOutput out, UUID id) throws IOException {
		out.writeLong(id.getMostSignificantBits());
		out.writeLong(id.getLeastSignificantBits());
	}

	public static UUID readUuid(DataInput in) throws IOException {
		return new UUID(in.readLong(), in.readLong());
	}

	public static void writeString(DataOutput out, String value) throws IOException {
		String safe = value == null ? "" : value;
		if (safe.length() > MAX_STRING) {
			safe = safe.substring(0, MAX_STRING);
		}
		out.writeUTF(safe);
	}

	public static String readString(DataInput in) throws IOException {
		String value = in.readUTF();
		return value.length() > MAX_STRING ? value.substring(0, MAX_STRING) : value;
	}

	public static boolean finite(double... values) {
		for (double value : values) {
			if (!Double.isFinite(value)) {
				return false;
			}
		}
		return true;
	}
}
