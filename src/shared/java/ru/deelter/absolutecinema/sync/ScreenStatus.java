package ru.deelter.absolutecinema.sync;

/** What the server is doing for a screen before its media can play, shown on the screen. */
public enum ScreenStatus {
	NONE,
	/** The server downloads from the source site. */
	DOWNLOADING,
	/** The server converts the file into what players get. */
	CONVERTING,
	/** Viewers download from the server; progress is the share of them that are ready. */
	BUFFERING,
	FAILED;

	private static final ScreenStatus[] VALUES = values();

	public static ScreenStatus of(int ordinal) {
		return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : NONE;
	}
}
