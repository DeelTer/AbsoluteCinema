package ru.deelter.absolutecinema.client.media;

import org.lwjgl.BufferUtils;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;
import ru.deelter.absolutecinema.AbsoluteCinema;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An FFmpeg process decoding the audio to 48 kHz PCM, streamed into an OpenAL source of the game's own context.
 * <p>
 * This is the clock of a player: the position is the number of samples OpenAL has played, so it is exact and
 * keeps counting media time when the speed changes. Speed is the source's pitch, which is how drift is closed
 * without jumping: 3 % faster for a few seconds is not noticed, a seek is.
 */
final class AudioOutput implements AutoCloseable {

	static final int SAMPLE_RATE = 48_000;
	/** Every output alive, so a disconnect can silence all of them at once, even one a screen lost track of. */
	private static final java.util.Set<AudioOutput> ALIVE = java.util.concurrent.ConcurrentHashMap.newKeySet();
	private static final int BUFFERS = 8;
	private static final int CHUNK_FRAMES = 2048;

	private final int channels;
	private final long startNanos;
	private final Process process;
	private final Thread thread;
	private volatile boolean closed;
	private volatile boolean ended;
	private volatile boolean failed;
	private volatile boolean everPlayed;

	// set by the player, applied by the audio thread
	private volatile boolean paused = true;
	private volatile long playAtNanos;
	private volatile float gain = 1F;
	private volatile float pitch = 1F;
	private volatile boolean positional;
	private volatile float x;
	private volatile float y;
	private volatile float z;
	private volatile float referenceDistance = 1F;
	private volatile float maxDistance = 32F;

	// written by the audio thread
	private volatile long playedFrames;
	private volatile long stampNanos;
	private volatile boolean running;

	AudioOutput(Path ffmpeg, String input, long startNanos, boolean mono) throws IOException {
		this.channels = mono ? 1 : 2;
		this.startNanos = startNanos;
		List<String> command = new ArrayList<>(List.of(ffmpeg.toString(), "-nostdin", "-hide_banner",
				"-loglevel", "error"));
		command.addAll(Inputs.args(input, startNanos));
		command.addAll(List.of("-vn", "-sn", "-dn", "-ac", Integer.toString(channels),
				"-ar", Integer.toString(SAMPLE_RATE), "-f", "s16le", "pipe:1"));
		process = Processes.start(command);
		ALIVE.add(this);
		thread = Thread.ofPlatform().daemon().name("cinema-audio").priority(Thread.MAX_PRIORITY - 1).start(this::run);
	}

	/** Loudness of each chunk handed to OpenAL, by the frame it starts at: read back as it is heard. */
	private static final int LEVELS = 128;
	private final long[] levelFrames = new long[LEVELS];
	private final float[] levels = new float[LEVELS];
	private int levelHead;
	private long framesQueued;

	/** Decoded audio waiting for OpenAL: about two and a half seconds, so beats are known before they play. */
	private static final int AHEAD_FRAMES = SAMPLE_RATE * 5 / 2;
	private final java.util.ArrayDeque<byte[]> ahead = new java.util.ArrayDeque<>();
	private int aheadFrames;

	/** Beats found while decoding, by the frame they start at; and the detector's state. */
	private final java.util.ArrayDeque<Long> beatFrames = new java.util.ArrayDeque<>();
	private static final int BEAT_WINDOW_FRAMES = SAMPLE_RATE / 100;
	private static final long BEAT_GAP_FRAMES = SAMPLE_RATE * 24 / 100;
	private final double[] bandEnergy = new double[3];
	private final double[] previousBand = new double[3];
	private final double[] averageRise = new double[3];
	private double bass;
	private double lowMid;
	private int beatWindowFrames;
	private long beatLastFrame = -BEAT_GAP_FRAMES;

	/** Three bands keep a kick or a hi-hat visible even when the rest of the mix is loud. */
	private void analyzeBeats(byte[] pcm, int frames) {
		for (int frame = 0; frame < frames; frame++) {
			int offset = frame * channels * 2;
			double sample = 0;
			for (int channel = 0; channel < channels; channel++) {
				int index = offset + channel * 2;
				sample += (short) ((pcm[index] & 0xFF) | pcm[index + 1] << 8);
			}
			sample /= 32768.0 * channels;
			bass += 0.022 * (sample - bass);
			lowMid += 0.21 * (sample - lowMid);
			double middle = lowMid - bass;
			double treble = sample - lowMid;
			bandEnergy[0] += bass * bass;
			bandEnergy[1] += middle * middle;
			bandEnergy[2] += treble * treble;

			if (++beatWindowFrames == BEAT_WINDOW_FRAMES) {
				detectBeat(framesQueued + frame + 1 - BEAT_WINDOW_FRAMES);
				beatWindowFrames = 0;
			}
		}
	}

	private void detectBeat(long frame) {
		boolean onset = false;
		for (int band = 0; band < bandEnergy.length; band++) {
			double level = Math.sqrt(bandEnergy[band] / BEAT_WINDOW_FRAMES);
			double rise = Math.max(0, level - previousBand[band]);
			// Treble alone needs a stronger attack, so quiet hi-hats and vocal texture don't flood the chart.
			double threshold = band == 2
					? Math.max(0.009, averageRise[band] * 4.0 + previousBand[band] * 0.25)
					: Math.max(0.005, averageRise[band] * 3.2 + previousBand[band] * 0.18);
			onset |= rise > threshold;
			averageRise[band] += (rise - averageRise[band]) * 0.025;
			previousBand[band] = level;
			bandEnergy[band] = 0;
		}
		if (onset && frame - beatLastFrame >= BEAT_GAP_FRAMES) {
			beatLastFrame = frame;
			synchronized (beatFrames) {
				beatFrames.addLast(frame);
				while (beatFrames.size() > 64) {
					beatFrames.removeFirst();
				}
			}
		}
	}

	/** Media positions (nanoseconds) of the beats still to be heard, earliest first. */
	public long[] beatsAhead() {
		long now = playedFrames;
		synchronized (beatFrames) {
			return beatFrames.stream().filter(frame -> frame > now)
					.mapToLong(frame -> Math.max(0, startNanos) + frame * 1_000_000_000L / SAMPLE_RATE).toArray();
		}
	}

	private void loudness(byte[] chunk, int frames) {
		long sum = 0;
		int samples = frames * channels;
		// little-endian 16 bit, every other sample is plenty for a level
		for (int i = 0; i + 1 < samples * 2; i += 4) {
			int sample = (short) ((chunk[i] & 0xFF) | chunk[i + 1] << 8);
			sum += (long) sample * sample;
		}
		double rms = Math.sqrt(sum / Math.max(1.0, samples / 2.0)) / 32768.0;
		analyzeBeats(chunk, frames);
		synchronized (levels) {
			levelFrames[levelHead] = framesQueued;
			levels[levelHead] = (float) rms;
			levelHead = (levelHead + 1) % LEVELS;
		}
		framesQueued += frames;
	}

	/** How loud what plays right now is: the raw RMS, 0..1 (mastered music sits high; the renderer adapts). */
	public float level() {
		long now = playedFrames;
		float best = 0F;
		long bestFrame = Long.MIN_VALUE;
		synchronized (levels) {
			for (int i = 0; i < LEVELS; i++) {
				if (levelFrames[i] <= now && levelFrames[i] > bestFrame) {
					bestFrame = levelFrames[i];
					best = levels[i];
				}
			}
		}
		return Math.min(1F, best);
	}

	private void run() {
		int source = 0;
		int[] buffers = new int[BUFFERS];
		Map<Integer, Integer> framesIn = new HashMap<>();
		ByteBuffer pcm = BufferUtils.createByteBuffer(CHUNK_FRAMES * channels * 2).order(ByteOrder.nativeOrder());
		byte[] chunk = new byte[CHUNK_FRAMES * channels * 2];
		int format = channels == 1 ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;
		long processed = 0;
		try (InputStream in = process.getInputStream()) {
			source = AL10.alGenSources();
			AL10.alGenBuffers(buffers);
			if (AL10.alGetError() != AL10.AL_NO_ERROR) {
				failed = true;
				return;
			}
			List<Integer> idle = new ArrayList<>();
			for (int buffer : buffers) {
				idle.add(buffer);
			}
			boolean eof = false;
			while (!closed) {
				applySettings(source);
				int done = AL10.alGetSourcei(source, AL10.AL_BUFFERS_PROCESSED);
				for (int i = 0; i < done; i++) {
					int buffer = AL10.alSourceUnqueueBuffers(source);
					processed += framesIn.getOrDefault(buffer, 0);
					idle.add(buffer);
				}
				boolean wantPlay = !paused && System.nanoTime() >= playAtNanos;
				// read ahead of playback (a few chunks a turn, so the start isn't held up): beats are found
				// here, seconds before they are heard
				for (int turn = 0; turn < 4 && !eof && aheadFrames < AHEAD_FRAMES; turn++) {
					int read = in.readNBytes(chunk, 0, chunk.length);
					int frames = read / (channels * 2);
					if (frames == 0) {
						eof = true;
						break;
					}
					loudness(chunk, frames);
					ahead.addLast(java.util.Arrays.copyOf(chunk, frames * channels * 2));
					aheadFrames += frames;
					if (read < chunk.length) {
						eof = true;
					}
				}
				// keep the queue full, also while paused, so playback starts the moment it is told to
				while (!ahead.isEmpty() && !idle.isEmpty()) {
					byte[] data = ahead.removeFirst();
					int frames = data.length / (channels * 2);
					aheadFrames -= frames;
					int buffer = idle.removeLast();
					pcm.clear();
					pcm.put(data).flip();
					AL10.alBufferData(buffer, format, pcm, SAMPLE_RATE);
					AL10.alSourceQueueBuffers(source, buffer);
					framesIn.put(buffer, frames);
				}
				int state = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE);
				int queued = AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED);
				if (wantPlay && state != AL10.AL_PLAYING && queued > 0) {
					AL10.alSourcePlay(source);
					everPlayed = true;
				} else if (!wantPlay && state == AL10.AL_PLAYING) {
					AL10.alSourcePause(source);
				}
				int offset = queued > 0 ? AL10.alGetSourcei(source, AL11.AL_SAMPLE_OFFSET) : 0;
				playedFrames = processed + offset;
				stampNanos = System.nanoTime();
				running = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING;
				if (eof && queued == 0 && ahead.isEmpty()) {
					ended = true;
				}
				Thread.sleep(4);
			}
		} catch (IOException e) {
			if (!closed) {
				AbsoluteCinema.LOGGER.debug("Audio decoder stopped", e);
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (RuntimeException e) {
			// OpenAL went away, e.g. the game reloaded its sound engine
			AbsoluteCinema.LOGGER.debug("Audio output failed", e);
			failed = true;
		} finally {
			running = false;
			ALIVE.remove(this);
			if (source != 0) {
				try {
					AL10.alSourceStop(source);
					AL10.alSourcei(source, AL10.AL_BUFFER, 0);
					AL10.alDeleteSources(source);
					AL10.alDeleteBuffers(buffers);
				} catch (RuntimeException ignored) {
					// context already gone
				}
			}
		}
	}

	private void applySettings(int source) {
		// OpenAL caps a source at 1.0 unless told otherwise: allow up to 500 % of the original
		AL10.alSourcef(source, AL10.AL_MAX_GAIN, 5F);
		AL10.alSourcef(source, AL10.AL_GAIN, gain);
		AL10.alSourcef(source, AL10.AL_PITCH, pitch);
		if (positional && channels == 1) {
			AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
			AL10.alSource3f(source, AL10.AL_POSITION, x, y, z);
			AL10.alSourcef(source, AL10.AL_REFERENCE_DISTANCE, referenceDistance);
			AL10.alSourcef(source, AL10.AL_MAX_DISTANCE, maxDistance);
			AL10.alSourcef(source, AL10.AL_ROLLOFF_FACTOR, 1F);
		} else {
			AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
			AL10.alSource3f(source, AL10.AL_POSITION, 0F, 0F, 0F);
			AL10.alSourcef(source, AL10.AL_ROLLOFF_FACTOR, 0F);
		}
	}

	/** Media position now, extrapolated between the audio thread's updates. */
	long position() {
		long frames = playedFrames;
		long base = Math.max(0, startNanos) + frames * 1_000_000_000L / SAMPLE_RATE;
		if (running) {
			base += (long) ((System.nanoTime() - stampNanos) * pitch);
		}
		return base;
	}

	/** @return whether this output can be the clock: OpenAL works and the media has sound */
	boolean usable() {
		return !failed && !(ended && !everPlayed);
	}

	boolean ended() {
		return ended;
	}

	void play(long atLocalNanos) {
		playAtNanos = atLocalNanos;
		paused = false;
	}

	void pause() {
		paused = true;
	}

	void setPitch(float pitch) {
		this.pitch = pitch;
	}

	void setGain(float gain) {
		this.gain = gain;
	}

	void setPosition(boolean positional, float x, float y, float z, float referenceDistance, float maxDistance) {
		this.positional = positional;
		this.x = x;
		this.y = y;
		this.z = z;
		this.referenceDistance = referenceDistance;
		this.maxDistance = maxDistance;
	}

	static int aliveCount() {
		return ALIVE.size();
	}

	static void closeAll() {
		for (AudioOutput output : ALIVE) {
			output.close();
		}
	}

	@Override
	public void close() {
		closed = true;
		Processes.kill(process);
	}
}
