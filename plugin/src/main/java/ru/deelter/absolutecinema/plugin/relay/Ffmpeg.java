package ru.deelter.absolutecinema.plugin.relay;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The FFmpeg jobs of an import. Every input is read with {@code file} as the only allowed protocol. */
final class Ffmpeg {

	private static final Pattern DURATION = Pattern.compile("Duration: (\\d+):(\\d{2}):(\\d{2})\\.(\\d{2})");
	private static final Pattern VIDEO_STREAM = Pattern.compile("Stream #\\d+:\\d+.*?: Video: .*");
	/** Picture formats: such a stream is shown as a still for a while; a short clip (a GIF as MP4) is a video. */
	private static final Pattern IMAGE_CODEC = Pattern.compile("Video: (png|mjpeg|webp|bmp|tiff|qoi)\\b");
	/** A GIF is a picture only when it is a single frame: FFmpeg gives it (next to) no duration. */
	private static final Pattern GIF_CODEC = Pattern.compile("Video: gif\\b");
	private static final long STILL_GIF = 150_000_000L;
	private static final Pattern AUDIO_STREAM = Pattern.compile("Stream #\\d+:\\d+.*?: Audio: .*");

	private final Path executable;

	Ffmpeg(Path executable) {
		this.executable = executable;
	}

	/**
	 * What a file holds, read from what FFmpeg says about its input.
	 *
	 * @param image the video stream is a picture format (PNG, JPEG, WebP, BMP, TIFF, a one-frame GIF): a still image, not a clip
	 */
	record Probe(long durationNanos, boolean video, boolean audio, boolean attachedPicture, boolean image) {
	}

	Probe probe(Path file) throws IOException {
		List<String> command = base();
		command.addAll(List.of("-i", file.toString()));
		// no output: ffmpeg prints the input and exits with an error, that is expected
		StringBuilder output = new StringBuilder();
		Processes.run(command, 60, line -> {
			synchronized (output) {
				if (output.length() < 64_000) {
					output.append(line).append('\n');
				}
			}
		});
		String text;
		synchronized (output) {
			text = output.toString();
		}
		long duration = 0;
		Matcher match = DURATION.matcher(text);
		if (match.find()) {
			duration = ((Long.parseLong(match.group(1)) * 3600 + Long.parseLong(match.group(2)) * 60
					+ Long.parseLong(match.group(3))) * 1000 + Long.parseLong(match.group(4)) * 10) * 1_000_000L;
		}
		boolean video = false;
		boolean picture = false;
		boolean image = false;
		for (String line : text.split("\\R")) {
			if (VIDEO_STREAM.matcher(line).find()) {
				if (line.contains("(attached pic)")) {
					picture = true;
				} else {
					video = true;
					image |= IMAGE_CODEC.matcher(line).find()
							|| GIF_CODEC.matcher(line).find() && duration < STILL_GIF;
				}
			}
		}
		return new Probe(duration, video, AUDIO_STREAM.matcher(text).find(), picture, image);
	}

	/** Moves the index to the front, so players can start before the whole file arrives. No re-encoding. */
	void fastStart(Path in, Path out) throws IOException {
		List<String> command = base();
		command.addAll(List.of("-i", in.toString(), "-map", "0:v:0?", "-map", "0:a:0?", "-c", "copy",
				"-movflags", "+faststart", "-y", out.toString()));
		check(Processes.run(command, 600, null), "remux");
	}

	/** Only the sound of a file, copied as it is into an M4A that starts playing before it is all read. */
	void remuxAudio(Path in, Path out) throws IOException {
		List<String> command = base();
		command.addAll(List.of("-i", in.toString(), "-map", "0:a:0", "-vn", "-c", "copy",
				"-movflags", "+faststart", "-y", out.toString()));
		check(Processes.run(command, 600, null), "remux");
	}

	/** Re-encodes an untrusted file into plain H.264 + AAC, so players only ever decode what this server made. */
	void transcodeVideo(Path in, Path out, int maxHeight, long maxSeconds) throws IOException {
		List<String> command = base();
		command.addAll(List.of("-i", in.toString(), "-t", Long.toString(maxSeconds),
				"-map", "0:v:0", "-map", "0:a:0?",
				"-vf", "scale=-2:'min(" + maxHeight + ",ih)':flags=bicubic,format=yuv420p",
				"-c:v", "libx264", "-preset", "veryfast", "-crf", "23",
				"-c:a", "aac", "-b:a", "160k", "-ac", "2",
				"-movflags", "+faststart", "-y", out.toString()));
		check(Processes.run(command, 3600, null), "transcode");
	}

	/**
	 * A picture (PNG, JPEG, WebP, a one-frame GIF) as a still video of {@code seconds}: it then queues, loops, syncs
	 * and mirrors like any video. Two frames a second and a keyframe each second keep it tiny and quick to seek; a
	 * silent track keeps players that follow the audio clock happy.
	 */
	void stillVideo(Path in, Path out, int maxHeight, int seconds, Path music) throws IOException {
		List<String> command = base();
		command.addAll(List.of("-loop", "1", "-framerate", "2", "-i", in.toString()));
		if (music != null) {
			// background music under a picture, looped if the picture stays longer, fading out at the end
			command.addAll(List.of("-stream_loop", "-1", "-i", music.toString(), "-af",
					"afade=t=out:st=" + Math.max(0, seconds - 2) + ":d=2"));
		} else {
			command.addAll(List.of("-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo"));
		}
		command.addAll(List.of(
				"-t", Integer.toString(seconds), "-map", "0:v:0", "-map", "1:a:0",
				"-vf", "scale=-2:'min(" + maxHeight + ",ih)':flags=bicubic,pad=ceil(iw/2)*2:ceil(ih/2)*2,format=yuv420p",
				"-c:v", "libx264", "-preset", "veryfast", "-tune", "stillimage", "-crf", "20", "-r", "2", "-g", "2",
				"-c:a", "aac", "-b:a", music != null ? "96k" : "32k", "-ac", "2", "-movflags", "+faststart", "-y",
				out.toString()));
		check(Processes.run(command, 600, null), "picture");
	}

	/**
	 * Several pictures, one after another for {@code each} seconds, on one 16:9 canvas so none is cut. Like
	 * {@link #stillVideo}: two frames a second, music under them or silence.
	 */
	void slideshow(List<Path> pictures, Path out, int maxHeight, int each, Path music) throws IOException {
		int height = Math.max(144, Math.min(maxHeight, 1080)) & ~1;
		int width = (height * 16 / 9 + 1) & ~1;
		int total = each * pictures.size();
		List<String> command = base();
		StringBuilder graph = new StringBuilder();
		for (int i = 0; i < pictures.size(); i++) {
			command.addAll(List.of("-loop", "1", "-framerate", "2", "-t", Integer.toString(each),
					"-i", pictures.get(i).toString()));
			graph.append('[').append(i).append(":v]scale=").append(width).append(':').append(height)
					.append(":force_original_aspect_ratio=decrease:flags=bicubic,pad=").append(width).append(':')
					.append(height).append(":(ow-iw)/2:(oh-ih)/2,setsar=1,fps=2,format=yuv420p[v").append(i).append("];");
		}
		for (int i = 0; i < pictures.size(); i++) {
			graph.append("[v").append(i).append(']');
		}
		graph.append("concat=n=").append(pictures.size()).append(":v=1:a=0[v]");
		int audio = pictures.size();
		if (music != null) {
			command.addAll(List.of("-stream_loop", "-1", "-i", music.toString()));
			graph.append(";[").append(audio).append(":a]afade=t=out:st=").append(Math.max(0, total - 2))
					.append(":d=2[a]");
		} else {
			command.addAll(List.of("-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo"));
		}
		command.addAll(List.of("-filter_complex", graph.toString(), "-map", "[v]",
				"-map", music != null ? "[a]" : audio + ":a:0", "-t", Integer.toString(total),
				"-c:v", "libx264", "-preset", "veryfast", "-tune", "stillimage", "-crf", "20", "-r", "2", "-g", "2",
				"-c:a", "aac", "-b:a", music != null ? "96k" : "32k", "-ac", "2", "-movflags", "+faststart", "-y",
				out.toString()));
		check(Processes.run(command, 900, null), "slideshow");
	}

	void transcodeAudio(Path in, Path out, long maxSeconds) throws IOException {
		List<String> command = base();
		command.addAll(List.of("-i", in.toString(), "-t", Long.toString(maxSeconds), "-map", "0:a:0", "-vn",
				"-c:a", "aac", "-b:a", "192k", "-ac", "2", "-movflags", "+faststart", "-y", out.toString()));
		check(Processes.run(command, 1800, null), "transcode");
	}

	/** Any picture, from any source, becomes a fresh small PNG (the only format the game reads): players never decode the original. */
	void cover(Path in, Path out) throws IOException {
		List<String> command = base();
		command.addAll(List.of("-i", in.toString(), "-map", "0:v:0", "-frames:v", "1",
				"-vf", "scale=512:512:force_original_aspect_ratio=decrease,format=rgb24",
				"-c:v", "png", "-y", out.toString()));
		check(Processes.run(command, 60, null), "cover");
	}

	private List<String> base() {
		List<String> command = new ArrayList<>();
		command.add(executable.toString());
		command.addAll(List.of("-nostdin", "-hide_banner", "-loglevel", "info", "-protocol_whitelist", "file"));
		return command;
	}

	private static void check(Processes.Result result, String what) throws IOException {
		if (!result.ok()) {
			throw new IOException("FFmpeg " + what + " failed: " + lastLine(result.tail()));
		}
	}

	static String lastLine(String text) {
		String[] lines = text.strip().split("\\R");
		return lines.length == 0 ? "" : lines[lines.length - 1];
	}
}
