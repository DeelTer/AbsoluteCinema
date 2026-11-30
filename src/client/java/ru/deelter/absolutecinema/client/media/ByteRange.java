package ru.deelter.absolutecinema.client.media;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The bytes one HTTP answer carries, {@code start..end} of a file of {@code total} ({@code -1} if unknown).
 * A 206 may stop before the file does: only a download that reaches {@code total} is complete.
 */
record ByteRange(long start, long end, long total) {

	private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+|\\*)");

	long length() {
		return end - start + 1;
	}

	/**
	 * What an answer to {@code Range: bytes=have-} carries.
	 *
	 * @throws IOException if it does not start at {@code have} or does not make sense
	 */
	static ByteRange of(int status, String contentRange, long contentLength, long have) throws IOException {
		if (status == 200) {
			return contentLength < 0 ? new ByteRange(0, -1, -1) : new ByteRange(0, contentLength - 1, contentLength);
		}
		if (status != 206) {
			throw new IOException("relay answered HTTP " + status);
		}
		Matcher match = contentRange == null ? null : CONTENT_RANGE.matcher(contentRange.strip());
		if (match == null || !match.matches()) {
			throw new IOException("relay answered an unreadable range: " + contentRange);
		}
		long start = Long.parseLong(match.group(1));
		long end = Long.parseLong(match.group(2));
		long total = match.group(3).equals("*") ? -1 : Long.parseLong(match.group(3));
		if (start != have || end < start || total >= 0 && end >= total
				|| contentLength >= 0 && contentLength != end - start + 1) {
			throw new IOException("relay answered an unexpected range: " + contentRange);
		}
		return new ByteRange(start, end, total);
	}

	/** Whether {@code downloaded} bytes make the whole file. Unknown size: only when the stream ended. */
	static boolean complete(long downloaded, long total) {
		return total < 0 || downloaded == total;
	}
}
