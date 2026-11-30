package ru.deelter.absolutecinema.sync;

/** Where a screen's playback is. */
public enum Phase {
	/** Nothing loaded. */
	IDLE,
	/** Media chosen, server or viewers still preparing it. Timeline is paused. */
	LOADING,
	PLAYING,
	PAUSED,
	ENDED;

	private static final Phase[] VALUES = values();

	public static Phase of(int ordinal) {
		return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : IDLE;
	}
}
