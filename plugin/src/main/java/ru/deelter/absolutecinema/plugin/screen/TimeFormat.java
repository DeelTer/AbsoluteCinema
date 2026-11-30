package ru.deelter.absolutecinema.plugin.screen;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Times as people type and read them: {@code 90}, {@code 1:30}, {@code 1:02:03}, {@code 1h2m3s}. */
public final class TimeFormat {

	private static final Pattern UNITS = Pattern.compile("(?:(\\d{1,3})h)?(?:(\\d{1,4})m)?(?:(\\d{1,6})s)?");

	private TimeFormat() {
	}

	/** @return nanoseconds, or -1 if the text is no time */
	public static long parse(String text) {
		String value = text.strip().toLowerCase();
		if (value.isEmpty()) {
			return -1;
		}
		try {
			if (value.contains(":")) {
				String[] parts = value.split(":");
				if (parts.length > 3) {
					return -1;
				}
				long seconds = 0;
				for (String part : parts) {
					seconds = seconds * 60 + Long.parseLong(part);
				}
				return seconds * 1_000_000_000L;
			}
			if (value.chars().allMatch(Character::isDigit)) {
				return Long.parseLong(value) * 1_000_000_000L;
			}
			Matcher match = UNITS.matcher(value);
			if (!match.matches()) {
				return -1;
			}
			long seconds = 0;
			if (match.group(1) != null) {
				seconds += Long.parseLong(match.group(1)) * 3600;
			}
			if (match.group(2) != null) {
				seconds += Long.parseLong(match.group(2)) * 60;
			}
			if (match.group(3) != null) {
				seconds += Long.parseLong(match.group(3));
			}
			return seconds * 1_000_000_000L;
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	public static String format(long nanos) {
		long total = Math.max(0, nanos / 1_000_000_000L);
		long hours = total / 3600;
		long minutes = total / 60 % 60;
		long seconds = total % 60;
		return hours > 0 ? "%d:%02d:%02d".formatted(hours, minutes, seconds) : "%d:%02d".formatted(minutes, seconds);
	}
}
