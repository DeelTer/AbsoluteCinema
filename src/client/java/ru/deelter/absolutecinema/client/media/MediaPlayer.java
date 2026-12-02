package ru.deelter.absolutecinema.client.media;

import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.client.config.ClientConfig;
import ru.deelter.absolutecinema.sync.DriftCorrector;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Plays one media file in step with the server's timeline.
 * <p>
 * The clock is the audio output, or the wall clock for media without sound. Every tick the screen tells the
 * player where the server is; {@link DriftCorrector} decides: nothing, a small speed change, or a seek. A seek
 * restarts the decoders a little ahead of the target, by how much the last seek landed late, so slow starts on a
 * weak machine don't chase the timeline forever.
 */
public final class MediaPlayer implements AutoCloseable {

	private static final long MIN_LEAD = 150_000_000L;
	private static final long MAX_LEAD = 4_000_000_000L;
	private static final long SETTLE = 1_500_000_000L;

	private final Path ffmpeg;
	private final MediaCache.Download download;
	private final MediaCache.Download sound;
	private final boolean audioOnly;
	private final int width;
	private final int height;
	private final long durationNanos;
	/** A live stream: starts at the live edge, never seeks, a resume jumps back to the edge. */
	private final boolean live;

	private static final int POOL = 5;

	private VideoDecoder video;
	private java.util.concurrent.ArrayBlockingQueue<java.nio.ByteBuffer> pool;
	/**
	 * The pool's native memory (5 frames, up to 40 MB at 1080p), freed when the player closes. Direct buffers wait
	 * for a full garbage collection, which with -XX:+DisableExplicitGC may come too late: every new video would
	 * add another 40 MB until "Direct buffer memory" runs out.
	 */
	private java.lang.foreign.Arena frames;
	private AudioOutput audio;
	private boolean paused = true;
	private long playAtLocal;
	private float rate = 1F;
	/** For media without sound: position at {@link #wallAnchor}. */
	private long wallPosition;
	private long wallAnchor;
	private long lead = 300_000_000L;
	private long lastSeekLocal;
	private int revivals;
	/** When the last seeks happened: too many in a row means seeking does not help here, speed must do. */
	private final java.util.ArrayDeque<Long> recentSeeks = new java.util.ArrayDeque<>();
	private long noSeekUntil;
	private boolean measureLanding;
	private boolean ended;
	private String error;

	public MediaPlayer(Path ffmpeg, MediaCache.Download download, boolean audioOnly, int width, int height,
	                   long durationNanos) {
		this(ffmpeg, download, audioOnly, width, height, durationNanos, false);
	}

	public MediaPlayer(Path ffmpeg, MediaCache.Download download, boolean audioOnly, int width, int height,
	                   long durationNanos, boolean live) {
		this(ffmpeg, download, null, audioOnly, width, height, durationNanos, live);
	}

	/** @param sound the sound in another language, or null for the sound in {@code download} */
	public MediaPlayer(Path ffmpeg, MediaCache.Download download, MediaCache.Download sound, boolean audioOnly, int width,
	                   int height, long durationNanos, boolean live) {
		this.live = live;
		this.ffmpeg = ffmpeg;
		this.download = download;
		this.sound = sound;
		this.audioOnly = audioOnly;
		this.width = width;
		this.height = height;
		this.durationNanos = durationNanos;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	/** Loudness of what plays now, 0..1, for the glow around the screen. */
	public float level() {
		return audio == null || paused ? 0F : audio.level();
	}

	/** Changes when decoding restarts, including on seek or loop. */
	public Object rhythmSource() {
		return audio != null && audio.usable() && !audio.ended() ? audio : null;
	}

	public boolean rhythmPaused() {
		return paused;
	}

	/** Media positions of the beats still to come, known a couple of seconds ahead; none while paused. */
	public long[] beatsAhead() {
		return audio == null || paused ? new long[0] : audio.beatsAhead();
	}

	/** One line for the debug snapshot: position, state, speed, decoders. */
	public String debugLine() {
		return String.format(java.util.Locale.ROOT, "player at %.2f s, %s, speed %.3f, lead %d ms, video %s, audio %s%s",
				position() / 1e9, paused ? "paused" : "playing", rate, lead / 1_000_000,
				audioOnly ? "none" : video == null ? "OFF" : "on", audio == null ? "OFF" : ended() ? "ended" : "on",
				error == null ? "" : "; error: " + error);
	}

	public boolean audioOnly() {
		return audioOnly;
	}

	public String error() {
		return error;
	}

	public boolean started() {
		return video != null || audio != null;
	}

	/**
	 * @param target      where the server says playback is, media nanoseconds
	 * @param paused      server timeline paused, or not started yet
	 * @param playAtLocal local {@link System#nanoTime()} at which a scheduled start happens, 0 for now
	 */
	public void sync(long target, boolean paused, long playAtLocal) {
		long now = System.nanoTime();
		if (live) {
			syncLive(paused, now);
			return;
		}
		if (!started()) {
			restart(paused || playAtLocal > now ? target : target + lead, paused, playAtLocal);
			return;
		}
		// the decoders gave up long before the end (the file wasn't there yet, the relay refused): try again
		// every few seconds instead of staying silent and black until the next video
		// waiting longer each time (5, 10, 20, 40 s): a file that never plays doesn't start FFmpeg every 5 s
		if (ended() && durationNanos > 0 && target < durationNanos - 2_000_000_000L
				&& now - lastSeekLocal > 5_000_000_000L << Math.min(revivals, 3)) {
			revivals++;
			ru.deelter.absolutecinema.client.Debug.log("decoders stopped at {} ms of {} ms: starting them again (#{})",
					position() / 1_000_000, durationNanos / 1_000_000, revivals);
			restart(paused ? target : target + lead, paused, 0);
			return;
		}
		if (playAtLocal > now) {
			// scheduled start: sit on the first frame, the audio thread starts on the exact moment
			if (Math.abs(position() - target) > 50_000_000L) {
				restart(target, false, playAtLocal);
			} else if (this.paused || this.playAtLocal != playAtLocal) {
				resume(playAtLocal);
			}
			return;
		}
		if (now - lastSeekLocal < SETTLE) {
			applyPause(paused);
			return;
		}
		long local = position();
		// watchdog: playing, but the position stood still for a while (decoder stuck waiting for bytes)
		if (!paused && !this.paused && !ended()) {
			if (local != stallPosition) {
				stallPosition = local;
				stallSince = now;
			} else if (now - stallSince > STALL_NANOS) {
				ru.deelter.absolutecinema.client.Debug.log("player stuck at {} ms for {} s, restarting at {} ms",
						local / 1_000_000, (now - stallSince) / 1_000_000_000L, target / 1_000_000);
				stallSince = now;
				restart(target + lead, false, 0);
				return;
			}
		} else {
			stallSince = now;
		}
		if (measureLanding && !paused) {
			measureLanding = false;
			long late = target - local;
			lead = Math.clamp(lead + late, MIN_LEAD, MAX_LEAD);
		}
		DriftCorrector.Action action = ClientConfig.get().driftCorrector().decide(target, local, paused);
		if (action instanceof DriftCorrector.Seek && !paused && now < noSeekUntil) {
			// seeking kept landing late: catch up by speed for a while instead of restarting again and again
			action = new DriftCorrector.Rate(target > local ? 1.0 + MAX_CATCH_UP : 1.0 - MAX_CATCH_UP);
		}
		switch (action) {
			case DriftCorrector.Seek seek -> {
				ru.deelter.absolutecinema.client.Debug.log("drift {} ms: seeking to {} ms", (local - target) / 1_000_000,
						seek.positionNanos() / 1_000_000);
				countSeek(now);
				restart(paused ? seek.positionNanos() : seek.positionNanos() + lead, paused, 0);
			}
			case DriftCorrector.Rate r -> {
				applyPause(false);
				setRate((float) r.rate());
			}
			case DriftCorrector.None none -> applyPause(paused);
		}
	}

	private void syncLive(boolean paused, long now) {
		if (!started()) {
			restart(-1, paused, 0);
			return;
		}
		if (paused) {
			applyPause(true);
			return;
		}
		// back from a pause, or the stream broke off: start again at the live edge
		boolean broken = ended() && now - lastSeekLocal > 3_000_000_000L;
		if (this.paused || broken) {
			restart(-1, false, 0);
		}
	}

	private static final double MAX_CATCH_UP = 0.08;
	private static final long STALL_NANOS = 8_000_000_000L;
	private long stallPosition = -1;
	private long stallSince;
	private static final int STORM_SEEKS = 3;
	private static final long STORM_WINDOW = 30_000_000_000L;
	private static final long STORM_PAUSE = 20_000_000_000L;

	private void countSeek(long now) {
		recentSeeks.addLast(now);
		while (!recentSeeks.isEmpty() && now - recentSeeks.peekFirst() > STORM_WINDOW) {
			recentSeeks.removeFirst();
		}
		if (recentSeeks.size() >= STORM_SEEKS) {
			noSeekUntil = now + STORM_PAUSE;
			recentSeeks.clear();
		}
	}

	/** How many audio outputs are alive, for tests. */
	public static int activeOutputs() {
		return AudioOutput.aliveCount();
	}

	/** Silences everything the mod plays and stops every FFmpeg, for a disconnect or the game closing. */
	public static void stopEverything() {
		AudioOutput.closeAll();
		Processes.killAll();
	}

	private void restart(long position, boolean paused, long playAtLocal) {
		ru.deelter.absolutecinema.client.Debug.log("player restart at {} ms, paused {}, input {}", position / 1_000_000,
				paused, download.input());
		closeDecoders();
		long start = live ? -1 : durationNanos > 0 ? Math.clamp(position, 0, Math.max(0, durationNanos - 200_000_000L))
				: Math.max(0, position);
		ended = false;
		try {
			String input = download.input();
			ClientConfig config = ClientConfig.get();
			if (!audioOnly) {
				if (pool == null) {
					pool = new java.util.concurrent.ArrayBlockingQueue<>(POOL);
					frames = java.lang.foreign.Arena.ofShared();
					for (int i = 0; i < POOL; i++) {
						pool.add(frames.allocate((long) width * height * 4, 64).asByteBuffer());
					}
				}
				video = new VideoDecoder(ffmpeg, input, start, width, height, config.fps, config.hardwareDecoding,
						pool);
			}
			audio = new AudioOutput(ffmpeg, sound != null ? sound.input() : input, start, config.spatialAudio);
			error = null;
		} catch (IOException e) {
			error = e.getMessage();
			AbsoluteCinema.LOGGER.warn("Cannot start FFmpeg", e);
			closeDecoders();
		}
		wallPosition = start;
		wallAnchor = System.nanoTime();
		lastSeekLocal = wallAnchor;
		measureLanding = !paused && playAtLocal == 0;
		this.paused = true;
		setRate(1F);
		if (!paused) {
			resume(playAtLocal);
		}
	}

	private void applyPause(boolean pause) {
		if (pause && !paused) {
			wallPosition = position();
			wallAnchor = System.nanoTime();
			paused = true;
			if (audio != null) {
				audio.pause();
			}
		} else if (!pause && paused) {
			resume(0);
		}
	}

	private void resume(long atLocal) {
		long now = System.nanoTime();
		wallPosition = position();
		wallAnchor = Math.max(now, atLocal);
		paused = false;
		playAtLocal = atLocal;
		if (audio != null) {
			audio.play(atLocal);
		}
	}

	private void setRate(float newRate) {
		if (Math.abs(newRate - rate) < 0.001F) {
			return;
		}
		wallPosition = position();
		wallAnchor = Math.max(System.nanoTime(), wallAnchor);
		rate = newRate;
		if (audio != null) {
			audio.setPitch(newRate);
		}
	}

	/** Media position now. */
	public long position() {
		if (audio != null && audio.usable()) {
			return audio.position();
		}
		long now = System.nanoTime();
		if (paused || now < wallAnchor) {
			return wallPosition;
		}
		long pos = wallPosition + (long) ((now - wallAnchor) * rate);
		return durationNanos > 0 ? Math.min(pos, durationNanos) : pos;
	}

	public boolean ended() {
		return ended || video != null && video.ended() && (audio == null || audio.ended());
	}

	/** The frame to show now, or null if the last one still stands. Give it back with {@link #recycle}. */
	public VideoDecoder.Frame frame() {
		if (video == null) {
			return null;
		}
		long position = position();
		VideoDecoder.Frame frame = video.take(position);
		long now = System.nanoTime();
		// only after the window was minimised is a stale picture the renderer's fault; a slow download is not
		boolean idle = everMinimised && now - minimisedAt < 5_000_000_000L;
		// the game was minimised: nothing took frames, the decoder stopped while the sound went on. Rather than
		// race through every frame it missed, start the picture again where the sound is.
		// a decoder starved by the network is not helped by a restart: it reads the header again and opens yet
		// another connection, so the picture restarts only after the game stopped drawing
		if (frame != null && !paused && !live && idle && position - frame.ptsNanos() > VIDEO_BEHIND
				&& now - lastSeekLocal > SETTLE && now - videoRestartedAt > VIDEO_RESTART_GAP) {
			videoRestartedAt = now;
			ru.deelter.absolutecinema.client.Debug.log("picture {} ms behind the sound, restarting it at {} ms",
					(position - frame.ptsNanos()) / 1_000_000, position / 1_000_000);
			restartVideo(position + lead);
		}
		return frame;
	}

	private static final long VIDEO_BEHIND = 1_000_000_000L;
	private static final long VIDEO_RESTART_GAP = 3_000_000_000L;
	private long videoRestartedAt;
	/** When the game window was last seen minimised, by {@link #watchWindow}. */
	private static volatile long minimisedAt;
	/** nanoTime may start anywhere: no sentinel time, a flag says whether it ever happened. */
	private static volatile boolean everMinimised;

	/** Each client tick: notes when the window is minimised, the one case a picture restart helps. */
	public static void watchWindow(net.minecraft.client.Minecraft mc) {
		if (mc.getWindow().isIconified()) {
			minimisedAt = System.nanoTime();
			everMinimised = true;
		}
	}

	/** The picture alone starts again at {@code at}; the sound plays on untouched. */
	private void restartVideo(long at) {
		if (video == null || audioOnly) {
			return;
		}
		video.close();
		video = null;
		long start = durationNanos > 0 ? Math.clamp(at, 0, Math.max(0, durationNanos - 200_000_000L)) : Math.max(0, at);
		try {
			ClientConfig config = ClientConfig.get();
			video = new VideoDecoder(ffmpeg, download.input(), start, width, height, config.fps,
					config.hardwareDecoding, pool);
		} catch (IOException e) {
			error = e.getMessage();
			AbsoluteCinema.LOGGER.warn("Cannot restart the picture", e);
		}
	}

	public void recycle(VideoDecoder.Frame frame) {
		// into the shared pool, even if the decoder that made it is gone after a seek
		if (pool != null) {
			pool.offer(frame.pixels());
		}
	}

	public void setVolume(float gain) {
		if (audio != null) {
			audio.setGain(gain);
		}
	}

	public void setSoundPosition(boolean positional, double x, double y, double z, float reference, float max) {
		if (audio != null) {
			audio.setPosition(positional, (float) x, (float) y, (float) z, reference, max);
		}
	}

	private void closeDecoders() {
		if (video != null) {
			video.close();
			video = null;
		}
		if (audio != null) {
			audio.close();
			audio = null;
		}
	}

	@Override
	public void close() {
		closeDecoders();
		pool = null;
		if (frames != null) {
			// a decoder thread still reading into a buffer gets an IllegalStateException, never freed memory
			try {
				frames.close();
			} catch (IllegalStateException e) {
				// a thread is inside a buffer right now: let the garbage collector free it later
				AbsoluteCinema.LOGGER.debug("Frame memory still in use, left to the GC", e);
			}
			frames = null;
		}
	}
}
