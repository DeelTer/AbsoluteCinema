package ru.deelter.absolutecinema.client.media;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Decodes a real file with a real FFmpeg; runs after the plugin's network test left both behind. */
@EnabledIfSystemProperty(named = "cinema.ffmpeg", matches = ".+")
class VideoDecoderTest {

	@Test
	void decodesFramesOfTheRequestedSizeFromASeek() throws Exception {
		Path ffmpeg = Path.of(System.getProperty("cinema.ffmpeg"));
		Path media;
		try (Stream<Path> files = Files.list(Path.of(System.getProperty("cinema.media")))) {
			media = files.filter(f -> f.toString().endsWith(".mp4")).findFirst().orElseThrow();
		}
		long start = 5_000_000_000L;
		var pool = new java.util.concurrent.ArrayBlockingQueue<java.nio.ByteBuffer>(5);
		for (int i = 0; i < 5; i++) {
			pool.add(java.nio.ByteBuffer.allocateDirect(320 * 180 * 4));
		}
		try (VideoDecoder decoder = new VideoDecoder(ffmpeg, media.toString(), start, 320, 180, 30, false, pool)) {
			VideoDecoder.Frame last = null;
			long deadline = System.currentTimeMillis() + 15_000;
			int frames = 0;
			while (frames < 30 && System.currentTimeMillis() < deadline) {
				VideoDecoder.Frame frame = decoder.take(start + frames * 33_333_334L);
				if (frame == null) {
					Thread.sleep(10);
					continue;
				}
				assertEquals(320 * 180 * 4, frame.pixels().remaining());
				if (last == null) {
					assertEquals(start, frame.ptsNanos(), "first frame at the seek point");
				}
				last = frame;
				decoder.recycle(frame);
				frames++;
			}
			assertTrue(frames >= 30, "decoded " + frames);
		}
	}
}
