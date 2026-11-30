package ru.deelter.absolutecinema.plugin.relay;

import org.bukkit.configuration.ConfigurationSection;

/** The {@code sources} section of the config, read once per reload. */
public record ImportSettings(boolean directLinks, String proxy, String cookiesFile, int maxHeight,
                             long maxDurationSeconds, long maxFileBytes, String spotifySearch, int parallelImports,
                             int maxLiveStreams, int liveMaxHeight, int maxVideoKbps, int imageSeconds) {

	public static ImportSettings from(ConfigurationSection section) {
		if (section == null) {
			return new ImportSettings(true, "", "", 480, 4 * 3600, 4096L << 20, "youtube", 2, 1, 720, 1200, 30);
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
				Math.clamp(section.getInt("image-seconds", 30), 3, 3600));
	}
}
