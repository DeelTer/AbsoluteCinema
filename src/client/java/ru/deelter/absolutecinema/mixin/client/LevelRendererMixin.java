package ru.deelter.absolutecinema.mixin.client;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.client.AbsoluteCinemaClient;
import ru.deelter.absolutecinema.client.render.ScreenRenderer;
import ru.deelter.absolutecinema.client.window.WindowController;

/** Draws the screens with the world, where the game draws its own gizmos. */
@Mixin(LevelRenderer.class)
public class LevelRendererMixin {

	@Inject(method = "submitFeatures*", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/LevelRenderer;finalizeGizmoCollection()V"))
	private void absolutecinema$drawScreens(CallbackInfo ci, @Local(argsOnly = true) LevelRenderState state,
	                                        @Local(argsOnly = true) SubmitNodeCollector output,
	                                        @Local PoseStack poseStack) {
		try {
			WindowController.INSTANCE.frame(Minecraft.getInstance());
			ScreenRenderer.render(output, state.cameraRenderState.pos, poseStack, AbsoluteCinemaClient.link());
		} catch (RuntimeException e) {
			// a screen must never take the game down with it
			AbsoluteCinema.LOGGER.error("Cannot draw screens", e);
		}
	}
}
