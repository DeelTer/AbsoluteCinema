package ru.deelter.absolutecinema.client.media;

import ru.deelter.absolutecinema.AbsoluteCinema;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * An FFmpeg process that turns the media into raw RGBA frames of exactly the size of the texture, at a fixed
 * rate, letterboxed to the screen's shape. Frames wait in a small pool, so a decoder ahead of the clock blocks
 * instead of eating memory, and one that falls behind is caught up by dropping frames.
 */
public final class VideoDecoder implements AutoCloseable {

	/** A decoded picture and when it is shown, in media time. */
	public record Frame(long ptsNanos, ByteBuffer pixels) {
	}

	final int width;
	final int height;
	private final int fps;
	private final long startNanos;
	private final Process process;
	private final Thread thread;
	/** Shared with the player: a seek starts a new decoder but reuses the same pixel buffers. */
	private final ArrayBlockingQueue<ByteBuffer> free;
	private final ArrayBlockingQueue<Frame> ready;
	private volatile boolean closed;
	private volatile boolean ended;
	private Frame peeked;
	private ByteBuffer inFlight;

	VideoDecoder(Path ffmpeg, String input, long startNanos, int width, int height, int fps, boolean hardware,
	             ArrayBlockingQueue<ByteBuffer> pool) throws IOException {
		this.width = width;
		this.height = height;
		this.fps = fps;
		this.startNanos = startNanos;
		this.free = pool;
		this.ready = new ArrayBlockingQueue<>(pool.remainingCapacity() + pool.size() + 4);
		List<String> command = new ArrayList<>(List.of(ffmpeg.toString(), "-nostdin", "-hide_banner",
				"-loglevel", "error"));
		if (hardware) {
			command.addAll(List.of("-hwaccel", "auto"));
		}
		command.addAll(Inputs.args(input, startNanos));
		command.addAll(List.of("-an", "-sn", "-dn",
				"-vf", "fps=" + fps + ",scale=" + width + ":" + height
						+ ":force_original_aspect_ratio=decrease:flags=bilinear,pad=" + width + ":" + height
						+ ":(ow-iw)/2:(oh-ih)/2:color=black,format=rgba",
				"-f", "rawvideo", "pipe:1"));
		process = Processes.start(command);
		thread = Thread.ofPlatform().daemon().name("cinema-video").start(this::run);
	}

	private void run() {
		long index = 0;
		try (InputStream in = process.getInputStream(); ReadableByteChannel channel = Channels.newChannel(in)) {
			while (!closed) {
				inFlight = free.poll(200, TimeUnit.MILLISECONDS);
				ByteBuffer buffer = inFlight;
				if (buffer == null) {
					continue;
				}
				buffer.clear();
				while (buffer.hasRemaining()) {
					if (channel.read(buffer) < 0) {
						ended = true;
						return;
					}
				}
				buffer.flip();
				long pts = Math.max(0, startNanos) + index * 1_000_000_000L / fps;
				index++;
				Frame frame = new Frame(pts, buffer);
				while (!closed) {
					if (ready.offer(frame, 200, TimeUnit.MILLISECONDS)) {
						inFlight = null;
						break;
					}
				}
			}
		} catch (IOException | IllegalStateException e) {
			// IllegalStateException: the player closed and freed the frame memory under this thread
			if (!closed) {
				AbsoluteCinema.LOGGER.debug("Video decoder stopped", e);
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} finally {
			ended = true;
			if (inFlight != null) {
				free.offer(inFlight);
			}
			if (closed) drainReady();
		}
	}

	/**
	 * The newest frame due at {@code clockNanos}, older ones are dropped. Null if none is due or nothing new.
	 * The caller gives the pixels back with {@link #recycle} after using them.
	 */
	Frame take(long clockNanos) {
		Frame due = null;
		while (true) {
			Frame next = peeked != null ? peeked : ready.poll();
			peeked = null;
			if (next == null) {
				break;
			}
			if (next.ptsNanos() > clockNanos) {
				peeked = next;
				break;
			}
			if (due != null) {
				recycle(due);
			}
			due = next;
		}
		return due;
	}

	void recycle(Frame frame) {
		free.offer(frame.pixels());
	}

	boolean ended() {
		return ended && ready.isEmpty() && peeked == null;
	}

	@Override
	public void close() {
		closed = true;
		Processes.kill(process);
		thread.interrupt();
		// give every buffer back for the next decoder
		if (peeked != null) {
			free.offer(peeked.pixels());
			peeked = null;
		}
		drainReady();
	}

	private void drainReady() {
		for (Frame frame; (frame = ready.poll()) != null; ) {
			free.offer(frame.pixels());
		}
	}
}
