package ru.deelter.absolutecinema.mixin.client;

import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.deelter.absolutecinema.client.Immersion;

/**
 * Immersion darkens the world through the lightmap: daylight, the ambient floor and night vision are scaled
 * down; light from lamps and torches stays. Scaling, not the Darkness effect's subtraction: in daylight the light adds up past 1 and a
 * subtraction is clipped away, so it only showed at night.
 */
@Mixin(LightmapRenderStateExtractor.class)
public class LightmapMixin {

	@Inject(method = "extract", at = @At("TAIL"))
	private void absolutecinema$immersion(LightmapRenderState state, float partialTick, CallbackInfo ci) {
		float keep = 1F - Immersion.darkness();
		if (keep >= 1F) {
			return;
		}
		state.skyFactor *= keep;
		// block light stays: lamps keep glowing like a cinema's exit signs, and the timeline and names under a
		// screen, drawn at full light, stay readable in the dark
		state.nightVisionEffectIntensity *= keep;
		state.ambientColor = new org.joml.Vector3f(state.ambientColor).mul(keep);
		// the brightness option lifts dark tones back up: let it lift less
		state.brightness *= keep;
		state.needsUpdate = true;
	}
}
