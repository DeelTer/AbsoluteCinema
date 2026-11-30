package ru.deelter.absolutecinema.mixin.client;

import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.deelter.absolutecinema.client.Immersion;

/** Immersion turns the game's sounds down; the screens' own audio does not go through here. */
@Mixin(SoundEngine.class)
public class SoundEngineMixin {

	@Inject(method = "calculateVolume(FLnet/minecraft/sounds/SoundSource;)F", at = @At("RETURN"), cancellable = true)
	private void absolutecinema$immersion(float volume, SoundSource source, CallbackInfoReturnable<Float> cir) {
		float factor = Immersion.soundFactor();
		if (factor < 1F) {
			cir.setReturnValue(cir.getReturnValueF() * factor);
		}
	}
}
