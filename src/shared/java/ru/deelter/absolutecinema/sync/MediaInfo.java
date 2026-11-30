package ru.deelter.absolutecinema.sync;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * What a screen plays. Files are always on the server's relay: clients never fetch from the original site.
 *
 * @param file      path on the relay, e.g. {@code media/yt-abc.mp4}, or {@code live/<key>/index.m3u8}
 * @param cover     path of the cover picture on the relay, empty if none
 * @param audioOnly music: the screen shows the cover, title and artist instead of a picture
 * @param live      a live stream: no duration, no seeking, everyone watches the live edge
 */
public record MediaInfo(String file, boolean audioOnly, String title, String artist, String cover,
                        long durationNanos, String source, boolean live) {

	public void write(DataOutput out) throws IOException {
		Wire.writeString(out, file);
		out.writeBoolean(audioOnly);
		Wire.writeString(out, title);
		Wire.writeString(out, artist);
		Wire.writeString(out, cover);
		out.writeLong(durationNanos);
		Wire.writeString(out, source);
		out.writeBoolean(live);
	}

	public static MediaInfo read(DataInput in) throws IOException {
		return new MediaInfo(Wire.readString(in), in.readBoolean(), Wire.readString(in), Wire.readString(in),
				Wire.readString(in), Math.max(0, in.readLong()), Wire.readString(in), in.readBoolean());
	}

	/** Relay paths are restricted to these shapes on both sides. */
	public static boolean safePath(String path) {
		return path != null && (path.matches("media/[a-z0-9-]{1,80}\\.(mp4|m4a|mp3|ogg|webm|jpg|png)")
				|| path.matches("live/[a-z0-9-]{1,40}/index\\.m3u8"));
	}
}
