package ru.deelter.absolutecinema.mixin.client;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.deelter.absolutecinema.client.window.WindowController;

/** The mouse wheel moves or resizes a grabbed window instead of switching the hotbar slot. */
@Mixin(MouseHandler.class)
public class MouseHandlerMixin {

	@Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
	private void absolutecinema$scrollWindow(long window, double horizontal, double vertical, CallbackInfo ci) {
		if (WindowController.INSTANCE.scroll(vertical)) {
			ci.cancel();
		}
	}
}
