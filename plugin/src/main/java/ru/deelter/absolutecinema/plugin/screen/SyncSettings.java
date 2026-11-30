package ru.deelter.absolutecinema.plugin.screen;

import org.bukkit.configuration.file.FileConfiguration;

/** The {@code sync}, {@code screens} and {@code windows} sections of the config. */
public record SyncSettings(long readyTimeoutNanos, double readyShare, long startDelayNanos, int viewersIntervalTicks,
                           int viewDistance, boolean resumeAfterRestart, int windowMaxDistance, float windowMaxWidth,
                           boolean windowSharing, boolean windowSharedByDefault, int windowHearRadius,
                           long windowGraceNanos, long importCooldownNanos) {

	public static SyncSettings from(FileConfiguration config) {
		return new SyncSettings(
				Math.max(1, config.getLong("sync.ready-timeout-seconds", 15)) * 1_000_000_000L,
				Math.clamp(config.getDouble("sync.ready-share", 0.8), 0.0, 1.0),
				Math.clamp(config.getLong("sync.start-delay-ms", 400), 0, 5000) * 1_000_000L,
				Math.clamp(config.getInt("sync.viewers-interval-ticks", 20), 5, 200),
				Math.clamp(config.getInt("screens.view-distance", 96), 16, 512),
				config.getBoolean("screens.resume-after-restart", true),
				Math.clamp(config.getInt("windows.max-distance", 16), 2, 64),
				(float) Math.clamp(config.getDouble("windows.max-width", 8.0), 0.5, 32.0),
				config.getBoolean("windows.allow-sharing", true),
				config.getBoolean("windows.shared-by-default", true),
				Math.clamp(config.getInt("windows.hear-radius", 32), 2, 128),
				Math.clamp(config.getLong("windows.leave-grace-minutes", 5), 0, 120) * 60_000_000_000L,
				Math.clamp(config.getLong("windows.import-cooldown-seconds", 5), 0, 600) * 1_000_000_000L);
	}
}
