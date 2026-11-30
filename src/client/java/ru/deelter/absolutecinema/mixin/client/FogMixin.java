package ru.deelter.absolutecinema.mixin.client;

import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.deelter.absolutecinema.client.Immersion;

/** Immersion darkens the fog: the horizon and the distance blend into the dark sky instead of glowing. */
@Mixin(FogRenderer.class)
public class FogMixin {

	@Inject(method = "computeFogColor", at = @At("TAIL"))
	private void absolutecinema$darkenFog(Camera camera, float partialTick, ClientLevel level, int renderDistance,
	                                      float darkenWorld, Vector4f color, CallbackInfo ci) {
		float keep = 1F - Immersion.darkness();
		if (keep < 1F) {
			color.set(color.x() * keep, color.y() * keep, color.z() * keep, color.w());
		}
	}
}
