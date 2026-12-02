package ru.deelter.absolutecinema.sync;

import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * What a screen plays. Files are always on the server's relay: clients never fetch from the original site.
 *
 * @param file      path on the relay, e.g. {@code media/yt-abc.mp4}, or {@code live/<key>/index.m3u8}
 * @param cover     path of the cover picture on the relay, empty if none
 * @param audioOnly music: the screen shows the cover, title and artist instead of a picture
 * @param live      a live stream: no duration, no seeking, everyone watches the live edge
 * @param language  language of the sound in {@code file} ({@code en-us}), empty if unknown
 * @param tracks    other languages of the sound, each a file next to {@code file}: see {@link #trackFile}
 */
public record MediaInfo(String file, boolean audioOnly, String title, String artist, String cover,
                        long durationNanos, String source, boolean live, String language, List<String> tracks) {

	public static final int MAX_TRACKS = 8;

	public MediaInfo {
		language = language == null ? "" : language;
		tracks = tracks == null ? List.of() : List.copyOf(tracks);
	}

	public MediaInfo(String file, boolean audioOnly, String title, String artist, String cover, long durationNanos,
	                 String source, boolean live) {
		this(file, audioOnly, title, artist, cover, durationNanos, source, live, "", List.of());
	}

	/**
	 * Writes the languages after what protocol 7 had: a message holding a MediaInfo ends with it, so an older
	 * client reads its part and ignores the rest.
	 */
	public void write(DataOutput out) throws IOException {
		Wire.writeString(out, file);
		out.writeBoolean(audioOnly);
		Wire.writeString(out, title);
		Wire.writeString(out, artist);
		Wire.writeString(out, cover);
		out.writeLong(durationNanos);
		Wire.writeString(out, source);
		out.writeBoolean(live);
		Wire.writeString(out, language);
		int count = Math.min(tracks.size(), MAX_TRACKS);
		out.writeByte(count);
		for (int i = 0; i < count; i++) {
			Wire.writeString(out, tracks.get(i));
		}
	}

	/** Reads the languages only when the message goes on: an older server sends none. */
	public static MediaInfo read(DataInput in) throws IOException {
		String file = Wire.readString(in);
		boolean audioOnly = in.readBoolean();
		String title = Wire.readString(in);
		String artist = Wire.readString(in);
		String cover = Wire.readString(in);
		long duration = Math.max(0, in.readLong());
		String source = Wire.readString(in);
		boolean live = in.readBoolean();
		String language = "";
		List<String> tracks = new ArrayList<>();
		if (in instanceof DataInputStream stream && stream.available() > 0) {
			String said = Wire.readString(in);
			language = safeLanguage(said) ? said : "";
			int count = Math.clamp(in.readUnsignedByte(), 0, MAX_TRACKS);
			for (int i = 0; i < count; i++) {
				String track = Wire.readString(in);
				if (safeLanguage(track) && !tracks.contains(track)) {
					tracks.add(track);
				}
			}
		}
		return new MediaInfo(file, audioOnly, title, artist, cover, duration, source, live, language, tracks);
	}

	/** Relay paths are restricted to these shapes on both sides. */
	public static boolean safePath(String path) {
		return path != null && (path.matches("media/[a-z0-9-]{1,100}\\.(mp4|m4a|mp3|ogg|webm|jpg|png)")
				|| path.matches("live/[a-z0-9-]{1,40}/index\\.m3u8"));
	}

	/** A language code as the relay names files with it: {@code ru}, {@code en-us}, {@code zh-hans}. */
	public static boolean safeLanguage(String code) {
		return code != null && code.matches("[a-z]{2,3}(-[a-z0-9]{2,8})?");
	}

	/**
	 * Where the sound in another language lies: {@code media/<stem>--<language>.m4a}. Two dashes never appear in
	 * the names of imports or of files an admin adds (their names are cleaned to single dashes).
	 */
	public static String trackFile(String file, String language) {
		int dot = file.lastIndexOf('.');
		return (dot < 0 ? file : file.substring(0, dot)) + "--" + language + ".m4a";
	}

	/**
	 * The track for a wanted language ({@code ru}, {@code en-us}), or null when the main file already speaks it or
	 * there is none: {@code en} takes {@code en-us}, {@code pt-br} takes {@code pt}.
	 */
	public String trackFor(String wanted) {
		if (wanted == null || wanted.isEmpty() || live || matches(language, wanted)) {
			return null;
		}
		for (String track : tracks) {
			if (track.equals(wanted)) {
				return track;
			}
		}
		for (String track : tracks) {
			if (matches(track, wanted)) {
				return track;
			}
		}
		return null;
	}

	private static boolean matches(String have, String wanted) {
		if (have.isEmpty()) {
			return false;
		}
		String a = have.split("-")[0];
		String b = wanted.split("-")[0];
		return a.equals(b);
	}
}
