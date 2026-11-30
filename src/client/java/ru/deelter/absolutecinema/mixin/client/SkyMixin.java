package ru.deelter.absolutecinema.mixin.client;

import net.minecraft.client.renderer.SkyRenderer;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import ru.deelter.absolutecinema.client.Immersion;

/**
 * Immersion darkens the sky dome too. The sky's colour reaches the renderer as an ARGB int in 26.2 and as a
 * vector in 26.3: one hook each, the one that does not exist in a version is skipped.
 */
@Mixin(SkyRenderer.class)
public class SkyMixin {

	@ModifyVariable(method = "renderSkyDisc(I)V", at = @At("HEAD"), argsOnly = true, require = 0)
	private int absolutecinema$darkenSky(int argb) {
		float keep = 1F - Immersion.darkness();
		if (keep >= 1F) {
			return argb;
		}
		int r = Math.round(((argb >> 16) & 0xFF) * keep);
		int g = Math.round(((argb >> 8) & 0xFF) * keep);
		int b = Math.round((argb & 0xFF) * keep);
		return argb & 0xFF000000 | r << 16 | g << 8 | b;
	}

	@ModifyVariable(method = "renderSkyDisc(Lcom/mojang/renderpearl/api/commands/RenderPass;Lorg/joml/Vector3fc;)V",
			at = @At("HEAD"), argsOnly = true, require = 0)
	private Vector3fc absolutecinema$darkenSkyVector(Vector3fc color) {
		float keep = 1F - Immersion.darkness();
		return keep >= 1F ? color : new Vector3f(color).mul(keep);
	}
}
