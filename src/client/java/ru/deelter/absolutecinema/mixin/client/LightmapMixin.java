package ru.deelter.absolutecinema.mixin.client;

import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.deelter.absolutecinema.client.Immersion;

/** Immersion darkens the world through the same lightmap term as the Darkness effect, without its pulsing. */
@Mixin(LightmapRenderStateExtractor.class)
public class LightmapMixin {

	@Inject(method = "extract", at = @At("TAIL"))
	private void absolutecinema$immersion(LightmapRenderState state, float partialTick, CallbackInfo ci) {
		float darkness = Immersion.darkness();
		if (darkness > state.darknessEffectScale) {
			state.darknessEffectScale = darkness;
			state.needsUpdate = true;
		}
	}
}
