package ru.deelter.absolutecinema.sync;

/**
 * Wire protocol shared by the Fabric mod and the Paper plugin. One plugin channel, every message starts with a
 * byte for its kind, the rest is written with {@link java.io.DataOutputStream}. Both sides compile this exact
 * class, so they cannot disagree.
 */
public final class Protocol {

	public static final String CHANNEL = "absolutecinema:main";
	public static final int VERSION = 7;
	/** Largest message the server sends; the client drops anything bigger. Client messages stay far smaller. */
	public static final int MAX_SERVER_MESSAGE = 32 * 1024;

	// client -> server

	/** {@code int version}. */
	public static final byte C_HELLO = 0x01;
	/** Clock probe: {@code long clientNanos}. */
	public static final byte C_PING = 0x02;
	/** Preload progress: {@code uuid screen, int generation, long bufferedNanos, boolean ready}. */
	public static final byte C_BUFFER = 0x03;
	/** Where local playback is: {@code uuid screen, int generation, long positionNanos}. Once per second. */
	public static final byte C_POSITION = 0x04;
	/** Pose of the sender's own screen: {@link WindowPose}. */
	public static final byte C_WINDOW_POSE = 0x05;
	/** Control from the screen menu: {@code uuid screen, byte action, long argument}. */
	public static final byte C_CONTROL = 0x06;
	/** Create a screen: {@code byte kind (CREATE_*), float width, float height, float curve, utf name, utf link}. */
	public static final byte C_CREATE = 0x07;
	/** Play from the menu: {@code uuid screen, boolean queue, utf source}. */
	public static final byte C_PLAY = 0x08;
	/**
	 * Edits a screen's queue: {@code uuid screen, int revision, byte op (QUEUE_MOVE, QUEUE_REMOVE), int index, int to}.
	 * Applied only if {@code revision} is still the screen's: otherwise the list moved on and is sent again.
	 */
	public static final byte C_QUEUE = 0x09;
	/** The client missed something of a screen (a newer generation turned up): {@code uuid screen}. */
	public static final byte C_RESYNC = 0x0A;

	// server -> client

	/** {@code int version}. */
	public static final byte S_HELLO = 0x41;
	/** {@code long clientNanos, long serverNanos}. */
	public static final byte S_PONG = 0x42;
	/** {@code uuid screen, int generation, byte phase, Timeline}. */
	public static final byte S_TIMELINE = 0x43;
	/** {@code uuid screen, int generation, int n, n x (uuid player, long positionNanos, boolean ready)}. */
	public static final byte S_VIEWERS = 0x44;
	/** {@code int port, utf host}. Port 0: no relay. */
	public static final byte S_RELAY = 0x45;
	/** Screen added or changed: {@link ScreenInfo}. */
	public static final byte S_SCREEN = 0x46;
	/** {@code uuid screen}. */
	public static final byte S_SCREEN_REMOVE = 0x47;
	/** {@code uuid screen, int generation, MediaInfo}. Generation changes with every new media. */
	public static final byte S_MEDIA = 0x48;
	/** {@code uuid screen, int generation}: nothing loaded any more. */
	public static final byte S_MEDIA_CLEAR = 0x49;
	/** Everything about screens is forgotten, for a world change. */
	public static final byte S_RESET = 0x4A;
	/** {@code uuid screen, byte ScreenStatus, float progress 0..1}: what the server is doing for this screen. */
	public static final byte S_STATUS = 0x4B;
	/** What the menu may offer: {@code boolean open, admin, control, ownScreens, votes}. */
	public static final byte S_MENU = 0x4C;
	/**
	 * What is queued on a screen: {@code uuid screen, int revision, int total, int count, count x string label}.
	 * {@code count} may be under {@code total}: the first ones that fit {@link #MAX_SERVER_MESSAGE}.
	 */
	public static final byte S_QUEUE = 0x4D;

	public static final byte QUEUE_MOVE = 0;
	public static final byte QUEUE_REMOVE = 1;

	// control actions
	public static final byte ACTION_PAUSE = 1;
	public static final byte ACTION_RESUME = 2;
	public static final byte ACTION_SEEK = 3;
	public static final byte ACTION_STOP = 4;
	public static final byte ACTION_SKIP = 5;
	public static final byte ACTION_LOOP_ON = 6;
	public static final byte ACTION_LOOP_OFF = 7;
	public static final byte ACTION_REMOVE = 8;
	/** Takes over a player's screen whose owner left, before it goes away. */
	public static final byte ACTION_CLAIM = 9;

	// what C_CREATE makes
	/** The player's own screen: seen by others, gone when they leave. */
	public static final byte CREATE_OWN = 0;
	/** A screen of the server, stored, at the block the admin looks at. */
	public static final byte CREATE_SERVER = 1;

	private Protocol() {
	}
}
