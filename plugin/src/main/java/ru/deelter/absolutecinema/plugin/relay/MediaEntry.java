package ru.deelter.absolutecinema.plugin.relay;

import ru.deelter.absolutecinema.sync.MediaInfo;

import java.util.List;

/**
 * A finished file in the media cache.
 *
 * @param file     relay path, {@code media/<key>.mp4} or {@code .m4a}
 * @param cover    relay path of the cover, empty if none
 * @param language language of the sound in {@code file}, empty if unknown
 * @param tracks   other languages of the sound, each in {@link MediaInfo#trackFile}
 */
public record MediaEntry(String key, String file, String cover, String title, String artist, long durationNanos,
                         boolean audioOnly, String source, boolean live, String language, List<String> tracks) {

	/** Entries saved by older versions have no languages. */
	public MediaEntry {
		language = language == null ? "" : language;
		tracks = tracks == null ? List.of() : List.copyOf(tracks);
	}

	/** Older entries on disk have no {@code live}: they are files. */
	public MediaEntry(String key, String file, String cover, String title, String artist, long durationNanos,
	                  boolean audioOnly, String source) {
		this(key, file, cover, title, artist, durationNanos, audioOnly, source, false);
	}

	public MediaEntry(String key, String file, String cover, String title, String artist, long durationNanos,
	                  boolean audioOnly, String source, boolean live) {
		this(key, file, cover, title, artist, durationNanos, audioOnly, source, live, "", List.of());
	}

	public MediaInfo info() {
		return new MediaInfo(file, audioOnly, title, artist, cover, durationNanos, source, live, language, tracks);
	}
}
