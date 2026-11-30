package ru.deelter.absolutecinema.mixin.client;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.deelter.absolutecinema.client.AbsoluteCinemaClient;
import ru.deelter.absolutecinema.client.gui.CinemaMenu;
import ru.deelter.absolutecinema.client.screen.Aim;
import ru.deelter.absolutecinema.client.screen.ClientScreen;
import ru.deelter.absolutecinema.client.window.WindowController;

/** Right click: on the handle under your screen takes it, on a screen opens its menu, while carrying puts it down. */
@Mixin(Minecraft.class)
public class MinecraftMixin {

	@Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
	private void absolutecinema$openScreenMenu(CallbackInfo ci) {
		Minecraft mc = (Minecraft) (Object) this;
		if (mc.gui.screen() != null || AbsoluteCinemaClient.link() == null || !AbsoluteCinemaClient.link().isConnected()) {
			return;
		}
		WindowController windows = WindowController.INSTANCE;
		// the game repeats a held right click: one click, one action
		if (windows.swallowRepeat()) {
			ci.cancel();
			return;
		}
		// carried with the grab key: a right click anywhere puts it down; held by the handle: letting go does
		if (windows.grabbing()) {
			if (windows.held()) {
				ci.cancel();
				return;
			}
			windows.toggle(null);
			windows.markUseHandled();
			ci.cancel();
			return;
		}
		ClientScreen handle = Aim.handle(mc, 16);
		if (handle != null) {
			windows.holdBy(handle);
			windows.markUseHandled();
			ci.cancel();
			return;
		}
		ClientScreen screen = Aim.lookedAt(mc, 32);
		if (screen != null) {
			windows.markUseHandled();
			mc.gui.setScreen(new CinemaMenu(AbsoluteCinemaClient.link(), screen));
			ci.cancel();
		}
	}

	/** Beat Saber: a left click is a swing at the blocks, not an attack on the world. */
	@Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
	private void absolutecinema$beatSaberSwing(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
		if (ru.deelter.absolutecinema.client.game.BeatSaber.on()) {
			ru.deelter.absolutecinema.client.game.BeatSaber.swing();
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
	private void absolutecinema$beatSaberHold(boolean down, CallbackInfo ci) {
		if (ru.deelter.absolutecinema.client.game.BeatSaber.on()) {
			ci.cancel();
		}
	}
}
