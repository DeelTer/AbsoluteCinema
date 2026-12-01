package ru.deelter.absolutecinema.client;

import net.minecraft.client.Minecraft;
import ru.deelter.absolutecinema.client.config.ClientConfig;
import ru.deelter.absolutecinema.client.media.DownloadPacing;
import ru.deelter.absolutecinema.client.media.MediaCache;
import ru.deelter.absolutecinema.client.media.Processes;
import ru.deelter.absolutecinema.client.net.ServerLink;
import ru.deelter.absolutecinema.client.screen.ClientScreen;
import ru.deelter.absolutecinema.client.screen.ScreenRegistry;

/**
 * Everything that might explain a problem, in the log every five seconds while debug is on: the network, the
 * game, each screen near enough to matter, the cache, the processes and the effects.
 */
public final class DebugSnapshot {

	private DebugSnapshot() {
	}

	public static void log(Minecraft mc, ServerLink link) {
		Runtime runtime = Runtime.getRuntime();
		ClientConfig config = ClientConfig.get();
		Debug.log("=== snapshot: {} fps, heap {}/{} MB, ffmpeg processes {}, {}",
				mc.getFps(), (runtime.totalMemory() - runtime.freeMemory()) >> 20, runtime.maxMemory() >> 20,
				Processes.running(), MediaCache.INSTANCE.budgetLine());
		Debug.log("  {}", DownloadPacing.INSTANCE.report(5.0));
		Debug.log("  link: {}; clock {}", link.diagnosis(), link.clock().isReady()
				? "offset ready, rtt " + link.clock().rttNanos() / 1_000_000 + " ms" : "not ready");
		Debug.log("  settings: quality {}p, fps {}, volume {}%, sound {}, playDistance {}, preload {}, maxActive {}, "
						+ "limit {} Mbps, glow {}, zoom {}, immersion {}%, beat saber {}",
				config.quality, config.fps, config.volume, config.spatialAudio ? "positional" : "stereo",
				config.playDistance, config.preloadDistance, config.maxActive, config.downloadLimitMbps,
				config.audioGlow, config.beatZoom, config.immersion,
				ru.deelter.absolutecinema.client.game.BeatSaber.on()
						? ru.deelter.absolutecinema.client.game.BeatSaber.mode() + ", "
						+ ru.deelter.absolutecinema.client.game.BeatSaber.state() : "off");
		long serverNow = link.clock().isReady() ? link.clock().toServer(System.nanoTime()) : -1;
		var eye = mc.player == null ? null : mc.player.getEyePosition();
		for (ClientScreen screen : ScreenRegistry.INSTANCE.screens()) {
			double distance = eye == null ? -1 : Math.sqrt(screen.center().distanceToSqr(eye));
			StringBuilder line = new StringBuilder();
			line.append(String.format(java.util.Locale.ROOT, "  screen '%s' %.0f blocks, hear %d, gen %d, %s, status %s",
					screen.info.name(), distance, screen.info.hearRadius(), screen.generation, screen.phase,
					screen.status));
			if (screen.media != null) {
				long serverAt = serverNow < 0 ? -1 : screen.timeline.positionAt(serverNow);
				line.append(String.format(java.util.Locale.ROOT, "; '%s' %.1f/%.1f s at the server",
						screen.media.title(), serverAt / 1e9, screen.media.durationNanos() / 1e9));
				var player = screen.player();
				if (player != null) {
					line.append("; ").append(player.debugLine());
					if (serverAt >= 0) {
						line.append(String.format(java.util.Locale.ROOT, ", drift %d ms",
								(serverAt - player.position()) / 1_000_000));
					}
				} else {
					line.append("; no player");
				}
				if (screen.download() != null) {
					line.append("; ").append(screen.download().debugLine());
				}
				line.append("; queue ").append(screen.queueTotal).append(", viewers ").append(screen.viewers.size());
			}
			Debug.log(line.toString());
		}
	}
}
