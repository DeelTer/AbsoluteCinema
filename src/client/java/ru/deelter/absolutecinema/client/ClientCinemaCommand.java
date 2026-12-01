package ru.deelter.absolutecinema.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.network.chat.Component;
import ru.deelter.absolutecinema.client.config.ClientConfig;
import ru.deelter.absolutecinema.client.net.ServerLink;
import ru.deelter.absolutecinema.client.screen.ClientScreen;
import ru.deelter.absolutecinema.client.screen.ScreenRegistry;

/**
 * {@code /cinemaclient}: what the mod sees, and the settings that matter most for sync, without a config screen.
 */
final class ClientCinemaCommand {

	private ClientCinemaCommand() {
	}

	private static int beatSaber(FabricClientCommandSource source, ru.deelter.absolutecinema.client.game.BeatSaber.Mode mode) {
		boolean on = ru.deelter.absolutecinema.client.game.BeatSaber.play(mode);
		source.sendFeedback(on ? Component.translatable("absolutecinema.beatsaber.mode",
				Component.translatable("absolutecinema.beatsaber.mode." + mode.name().toLowerCase(java.util.Locale.ROOT)))
				: Component.translatable("absolutecinema.beatsaber.off"));
		return 1;
	}

	static LiteralArgumentBuilder<FabricClientCommandSource> build(ServerLink link) {
		return ClientCommands.literal("cinemaclient")
				.executes(c -> status(c.getSource(), link))
				.then(ClientCommands.literal("status").executes(c -> status(c.getSource(), link)))
				.then(ClientCommands.literal("beatsaber").executes(c -> {
					boolean on = ru.deelter.absolutecinema.client.game.BeatSaber.toggle();
					c.getSource().sendFeedback(Component.translatable(on
							? "absolutecinema.beatsaber.on" : "absolutecinema.beatsaber.off"));
					return 1;
				}).then(ClientCommands.literal("chill").executes(c -> beatSaber(c.getSource(),
						ru.deelter.absolutecinema.client.game.BeatSaber.Mode.CHILL)))
				.then(ClientCommands.literal("normal").executes(c -> beatSaber(c.getSource(),
						ru.deelter.absolutecinema.client.game.BeatSaber.Mode.NORMAL)))
				.then(ClientCommands.literal("hard").executes(c -> beatSaber(c.getSource(),
						ru.deelter.absolutecinema.client.game.BeatSaber.Mode.HARD)))
				.then(ClientCommands.literal("offset").then(ClientCommands.argument("ms",
						com.mojang.brigadier.arguments.IntegerArgumentType.integer(-500, 500)).executes(c -> {
					var config = ru.deelter.absolutecinema.client.config.ClientConfig.get();
					config.beatSaberOffsetMs = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "ms");
					config.save();
					c.getSource().sendFeedback(Component.translatable("absolutecinema.beatsaber.offset",
							config.beatSaberOffsetMs));
					return 1;
				}))))
				.then(ClientCommands.literal("diagnose").executes(c -> {
					var source = c.getSource();
					source.sendFeedback(Component.literal("AbsoluteCinema: " + link.diagnosis()));
					var relay = link.relay();
					if (relay == null) {
						source.sendFeedback(Component.translatable(link.isConnected()
								? "absolutecinema.diagnose.no_relay" : "absolutecinema.diagnose.no_plugin"));
						return 1;
					}
					// the relay is plain HTTP over TCP: ask it for nothing and see whether and how fast it answers
					java.util.concurrent.CompletableFuture.runAsync(() -> {
						long start = System.nanoTime();
						String result;
						try {
							var connection = (java.net.HttpURLConnection) relay.resolve("media/").toURL().openConnection();
							ru.deelter.absolutecinema.client.net.RelayAuth.apply(connection);
							connection.setConnectTimeout(5000);
							connection.setReadTimeout(5000);
							connection.setRequestMethod("HEAD");
							int code = connection.getResponseCode();
							connection.disconnect();
							// asked for no file in particular: 404 means the port works
							String meaning = switch (code) {
								case 404, 200, 206 -> "reachable, works";
								case 403 -> "refused: the relay doesn't see this address as a player online "
										+ "(a proxy or VPN in between?)";
								case 503 -> "busy: too many downloads from this address or overall, try again";
								default -> "unexpected answer";
							};
							result = "relay " + relay.getHost() + ":" + relay.getPort() + " — " + meaning + " (HTTP "
									+ code + ", " + (System.nanoTime() - start) / 1_000_000 + " ms)";
						} catch (java.io.IOException e) {
							result = "relay " + relay.getHost() + ":" + relay.getPort() + " unreachable: "
									+ e.getClass().getSimpleName() + " " + e.getMessage()
									+ " (port closed or blocked by a firewall?)";
						}
						String line = result;
						source.getClient().execute(() -> source.sendFeedback(Component.literal(line)));
					});
					return 1;
				}))
				.then(ClientCommands.literal("reconnect").executes(c -> {
					link.reconnect();
					c.getSource().sendFeedback(Component.translatable("absolutecinema.command.reconnect"));
					return 1;
				}))
				.then(ClientCommands.literal("decoder").executes(c -> {
					c.getSource().sendFeedback(Component.translatable("absolutecinema.decoder.loading"));
					link.prepareDecoder().whenComplete((path, error) -> c.getSource().getClient().execute(() ->
							c.getSource().sendFeedback(Component.translatable(error == null
									? "absolutecinema.decoder.ready" : "absolutecinema.decoder.failed"))));
					return 1;
				}))
				.then(ClientCommands.literal("volume").then(ClientCommands.argument("percent",
						IntegerArgumentType.integer(0, 500)).executes(c -> {
					ClientConfig.get().volume = IntegerArgumentType.getInteger(c, "percent");
					ClientConfig.get().save();
					c.getSource().sendFeedback(Component.translatable("absolutecinema.command.volume",
							ClientConfig.get().volume));
					return 1;
				})))
				.then(ClientCommands.literal("quality").then(ClientCommands.argument("height",
						IntegerArgumentType.integer(360, 1080)).executes(c -> {
					ClientConfig.get().quality = IntegerArgumentType.getInteger(c, "height");
					ClientConfig.get().save();
					c.getSource().sendFeedback(Component.translatable("absolutecinema.command.quality",
							ClientConfig.get().qualityHeight()));
					return 1;
				})))
				.then(ClientCommands.literal("hide").then(ClientCommands.argument("player",
						com.mojang.brigadier.arguments.StringArgumentType.word()).suggests((c, b) -> {
					if (c.getSource().getClient().getConnection() != null) {
						for (var info : c.getSource().getClient().getConnection().getOnlinePlayers()) {
							b.suggest(info.getProfile().name());
						}
					}
					return b.buildFuture();
				}).executes(c -> hide(c.getSource(),
						com.mojang.brigadier.arguments.StringArgumentType.getString(c, "player"), true))))
				.then(ClientCommands.literal("unhide").then(ClientCommands.argument("player",
						com.mojang.brigadier.arguments.StringArgumentType.word()).executes(c -> hide(c.getSource(),
						com.mojang.brigadier.arguments.StringArgumentType.getString(c, "player"), false))))
				.then(ClientCommands.literal("others").executes(c -> {
					ClientConfig.get().othersScreens = !ClientConfig.get().othersScreens;
					ClientConfig.get().save();
					ScreenRegistry.INSTANCE.refreshHidden();
					c.getSource().sendFeedback(Component.translatable(ClientConfig.get().othersScreens
							? "absolutecinema.command.others_on" : "absolutecinema.command.others_off"));
					return 1;
				}))
				.then(ClientCommands.literal("debug").executes(c -> {
					ClientConfig.get().debug = !ClientConfig.get().debug;
					ClientConfig.get().save();
					c.getSource().sendFeedback(Component.translatable(ClientConfig.get().debug
							? "absolutecinema.command.debug_on" : "absolutecinema.command.debug_off"));
					return 1;
				}))
				.then(ClientCommands.literal("playback").executes(c -> {
					ClientConfig.get().playback = !ClientConfig.get().playback;
					ClientConfig.get().save();
					c.getSource().sendFeedback(Component.translatable(ClientConfig.get().playback
							? "absolutecinema.command.playback_on" : "absolutecinema.command.playback_off"));
					return 1;
				}));
	}

	/** Hides or shows the screens of a player for this client only, found by name among online players. */
	private static int hide(FabricClientCommandSource source, String name, boolean hide) {
		var connection = source.getClient().getConnection();
		var info = connection == null ? null : connection.getPlayerInfo(name);
		if (info == null) {
			source.sendError(Component.translatable("absolutecinema.command.no_player", name));
			return 0;
		}
		String id = info.getProfile().id().toString();
		if (hide) {
			ClientConfig.get().hiddenOwners.add(id);
		} else {
			ClientConfig.get().hiddenOwners.remove(id);
		}
		ClientConfig.get().save();
		ScreenRegistry.INSTANCE.refreshHidden();
		source.sendFeedback(Component.translatable(hide ? "absolutecinema.command.hidden"
				: "absolutecinema.command.shown", name));
		return 1;
	}

	private static int status(FabricClientCommandSource source, ServerLink link) {
		source.sendFeedback(Component.translatable("absolutecinema.command.status",
				Component.translatable(link.isConnected() ? "absolutecinema.yes" : "absolutecinema.no"),
				link.relay() == null ? "-" : link.relay().getHost() + ":" + link.relay().getPort(),
				link.decoder() != null ? "OK" : link.decoderError() == null ? "…" : link.decoderError(),
				link.clock().isReady() ? link.clock().rttNanos() / 1_000_000 + " ms" : "-"));
		for (ClientScreen screen : ScreenRegistry.INSTANCE.screens()) {
			if (screen.media == null) {
				continue;
			}
			long drift = screen.player() == null || !link.clock().isReady() ? 0
					: (screen.timeline.positionAt(link.clock().toServer(System.nanoTime())) - screen.player().position())
					/ 1_000_000;
			source.sendFeedback(Component.literal(" " + screen.info.name() + ": " + screen.phase.name().toLowerCase()
					+ ", " + screen.media.title() + ", download "
					+ (screen.download() == null ? "-" : Math.round(screen.download().progress() * 100) + "%")
					+ ", drift " + drift + " ms"));
		}
		return 1;
	}
}
