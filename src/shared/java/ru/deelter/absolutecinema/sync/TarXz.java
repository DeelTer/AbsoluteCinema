package ru.deelter.absolutecinema.sync;

import org.tukaani.xz.XZInputStream;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Reads one file out of a {@code .tar.xz} without the system's {@code tar}, which many Linux servers and
 * desktops have without xz support. Only regular files are read; nothing is written by its path in the archive.
 */
public final class TarXz {

	private static final int BLOCK = 512;

	private TarXz() {
	}

	/** @return whether {@code member} was found and copied */
	public static boolean extract(InputStream archive, String member, OutputStream out, long maxBytes)
			throws IOException {
		InputStream in = new XZInputStream(archive, 64 * 1024);
		byte[] header = new byte[BLOCK];
		String longName = null;
		while (readFully(in, header)) {
			if (isZero(header)) {
				return false;
			}
			String name = longName != null ? longName : name(header);
			longName = null;
			long size = octal(header, 124, 12);
			char type = (char) header[156];
			long padded = (size + BLOCK - 1) / BLOCK * BLOCK;
			if (type == 'L') {
				// GNU long name: the data is the name of the next entry
				if (size > 4096) {
					throw new IOException("Bad tar long name");
				}
				byte[] data = in.readNBytes((int) padded);
				longName = cString(data, 0, (int) size);
				continue;
			}
			if ((type == '0' || type == 0) && name.equals(member)) {
				if (size > maxBytes) {
					throw new IOException(member + " is larger than allowed");
				}
				copy(in, out, size);
				return true;
			}
			skip(in, padded);
		}
		return false;
	}

	private static String name(byte[] header) {
		String name = cString(header, 0, 100);
		String magic = cString(header, 257, 6);
		if (magic.startsWith("ustar")) {
			String prefix = cString(header, 345, 155);
			if (!prefix.isEmpty()) {
				name = prefix + "/" + name;
			}
		}
		return name;
	}

	private static String cString(byte[] data, int offset, int length) {
		int end = offset;
		while (end < offset + length && end < data.length && data[end] != 0) {
			end++;
		}
		return new String(data, offset, end - offset, StandardCharsets.UTF_8);
	}

	private static long octal(byte[] data, int offset, int length) throws IOException {
		long value = 0;
		for (int i = offset; i < offset + length; i++) {
			byte b = data[i];
			if (b == 0 || b == ' ') {
				if (value > 0) {
					break;
				}
				continue;
			}
			if (b < '0' || b > '7') {
				throw new IOException("Bad tar header");
			}
			value = value * 8 + (b - '0');
		}
		return value;
	}

	private static boolean readFully(InputStream in, byte[] buffer) throws IOException {
		int read = in.readNBytes(buffer, 0, buffer.length);
		if (read == 0) {
			return false;
		}
		if (read < buffer.length) {
			throw new IOException("Truncated tar");
		}
		return true;
	}

	private static boolean isZero(byte[] block) {
		for (byte b : block) {
			if (b != 0) {
				return false;
			}
		}
		return true;
	}

	private static void skip(InputStream in, long bytes) throws IOException {
		long left = bytes;
		while (left > 0) {
			long skipped = in.skip(left);
			if (skipped <= 0) {
				if (in.read() < 0) {
					throw new IOException("Truncated tar");
				}
				skipped = 1;
			}
			left -= skipped;
		}
	}

	private static void copy(InputStream in, OutputStream out, long size) throws IOException {
		byte[] buffer = new byte[1 << 16];
		long left = size;
		while (left > 0) {
			int read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
			if (read < 0) {
				throw new IOException("Truncated tar");
			}
			out.write(buffer, 0, read);
			left -= read;
		}
	}
}
