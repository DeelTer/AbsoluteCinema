package ru.deelter.absolutecinema.plugin.relay;

import ru.deelter.absolutecinema.sync.MediaInfo;

/**
 * A finished file in the media cache.
 *
 * @param file  relay path, {@code media/<key>.mp4} or {@code .m4a}
 * @param cover relay path of the cover, empty if none
 */
public record MediaEntry(String key, String file, String cover, String title, String artist, long durationNanos,
                         boolean audioOnly, String source, boolean live) {

	/** Older entries on disk have no {@code live}: they are files. */
	public MediaEntry(String key, String file, String cover, String title, String artist, long durationNanos,
	                  boolean audioOnly, String source) {
		this(key, file, cover, title, artist, durationNanos, audioOnly, source, false);
	}

	public MediaInfo info() {
		return new MediaInfo(file, audioOnly, title, artist, cover, durationNanos, source, live);
	}
}
