package ru.deelter.absolutecinema.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;
import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.client.hud.TimelineHud;
import ru.deelter.absolutecinema.client.net.ServerLink;
import ru.deelter.absolutecinema.client.window.WindowController;

public final class AbsoluteCinemaClient implements ClientModInitializer {

	private static ServerLink link;

	@Override
	public void onInitializeClient() {
		// files from the last session are not needed: a fresh start keeps the disk clean
		ru.deelter.absolutecinema.client.media.MediaCache.INSTANCE.clearOnStart();
		link = new ServerLink();
		link.register();
		WindowController.INSTANCE.register(link);
		ClientTickEvents.END_CLIENT_TICK.register(WindowController.INSTANCE::tick);
		// no FFmpeg may outlive the game
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING.register(
				mc -> {
					ru.deelter.absolutecinema.client.screen.ScreenRegistry.INSTANCE.clear();
					ru.deelter.absolutecinema.client.media.MediaCache.INSTANCE.shutdown();
				});
		// under the hotbar and everything else: the light is on the world, not on the HUD
		HudElementRegistry.addFirst(Identifier.fromNamespaceAndPath(AbsoluteCinema.MOD_ID, "dance_floor"),
				(graphics, delta) -> ru.deelter.absolutecinema.client.hud.DanceFloor.extract(graphics));
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(AbsoluteCinema.MOD_ID, "beatsaber"),
				(graphics, delta) -> ru.deelter.absolutecinema.client.game.BeatSaber.hud(graphics));
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(AbsoluteCinema.MOD_ID, "timeline"),
				(graphics, delta) -> TimelineHud.extract(graphics));
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) ->
				dispatcher.register(ClientCinemaCommand.build(link)));
	}

	public static ServerLink link() {
		return link;
	}
}
