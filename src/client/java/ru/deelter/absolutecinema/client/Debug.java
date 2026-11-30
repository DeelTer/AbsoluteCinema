package ru.deelter.absolutecinema.client;

import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.client.config.ClientConfig;

/**
 * Detailed logs of the whole route of a video, from the server's messages through the download and the local
 * stream to FFmpeg and the sync decisions, turned on with {@code /cinemaclient debug}. Every line goes to
 * latest.log with {@code [cinema-debug]}, so where playback got stuck can be read from one file.
 */
public final class Debug {

	private Debug() {
	}

	public static boolean on() {
		return net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("absolutecinema") && ClientConfig.get().debug;
	}

	public static void log(String message, Object... arguments) {
		if (on()) {
			AbsoluteCinema.LOGGER.info("[cinema-debug] " + message, arguments);
		}
	}
}
