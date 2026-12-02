package ru.deelter.absolutecinema.plugin.relay;

import org.bukkit.configuration.ConfigurationSection;
import ru.deelter.absolutecinema.sync.MediaInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The {@code sources} section of the config, read once per reload.
 *
 * @param audioLanguages languages of the sound a YouTube video is also downloaded in, when it has them
 */
public record ImportSettings(boolean directLinks, String proxy, String cookiesFile, int maxHeight,
                             long maxDurationSeconds, long maxFileBytes, String spotifySearch, int parallelImports,
                             int maxLiveStreams, int liveMaxHeight, int maxVideoKbps, int imageSeconds,
                             List<String> audioLanguages) {

	public ImportSettings {
		audioLanguages = audioLanguages == null ? List.of() : List.copyOf(audioLanguages);
	}

	public ImportSettings(boolean directLinks, String proxy, String cookiesFile, int maxHeight, long maxDurationSeconds,
	                      long maxFileBytes, String spotifySearch, int parallelImports, int maxLiveStreams,
	                      int liveMaxHeight, int maxVideoKbps, int imageSeconds) {
		this(directLinks, proxy, cookiesFile, maxHeight, maxDurationSeconds, maxFileBytes, spotifySearch,
				parallelImports, maxLiveStreams, liveMaxHeight, maxVideoKbps, imageSeconds, List.of());
	}

	public static ImportSettings from(ConfigurationSection section) {
		if (section == null) {
			return new ImportSettings(true, "", "", 480, 4 * 3600, 4096L << 20, "youtube", 2, 1, 720, 1200, 30,
					List.of("ru", "en"));
		}
		List<String> languages = new ArrayList<>();
		List<String> listed = section.isList("audio-languages") ? section.getStringList("audio-languages")
				: List.of("ru", "en");
		for (String code : listed) {
			String clean = code == null ? "" : code.strip().toLowerCase(Locale.ROOT).replace('_', '-');
			if (MediaInfo.safeLanguage(clean) && !languages.contains(clean) && languages.size() < MediaInfo.MAX_TRACKS) {
				languages.add(clean);
			}
		}
		return new ImportSettings(
				section.getBoolean("direct-links", true),
				section.getString("proxy", ""),
				section.getString("cookies-file", ""),
				Math.clamp(section.getInt("max-height", 480), 144, 2160),
				Math.max(60, section.getLong("max-duration-minutes", 240) * 60),
				Math.max(16, section.getLong("max-file-mb", 4096)) << 20,
				section.getString("spotify-search", "youtube"),
				Math.clamp(section.getInt("parallel-imports", 2), 1, 8),
				Math.clamp(section.getInt("max-live-streams", 2), 0, 16),
				Math.clamp(section.getInt("live-max-height", 720), 144, 1080),
				Math.clamp(section.getInt("max-video-kbps", 1200), 0, 50_000),
				Math.clamp(section.getInt("image-seconds", 30), 3, 3600),
				languages);
	}
}
