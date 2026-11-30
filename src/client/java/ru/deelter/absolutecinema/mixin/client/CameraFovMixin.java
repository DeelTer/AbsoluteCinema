package ru.deelter.absolutecinema.mixin.client;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.deelter.absolutecinema.client.Immersion;

/** Zoom on the beat, when chosen: the view narrows a little on each beat of a screen you hear. */
@Mixin(Camera.class)
public class CameraFovMixin {

	@Inject(method = "calculateFov", at = @At("RETURN"), cancellable = true)
	private void absolutecinema$beatZoom(float partialTick, CallbackInfoReturnable<Float> cir) {
		float zoom = Immersion.zoom(Minecraft.getInstance().options.fovEffectScale().get());
		if (zoom > 0F) {
			cir.setReturnValue(cir.getReturnValueF() * (1F - zoom));
		}
	}
}
