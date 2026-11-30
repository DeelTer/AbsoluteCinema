package ru.deelter.absolutecinema.client;

import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;
import ru.deelter.absolutecinema.client.config.ClientConfig;

/**
 * Immersion, like a headset's cinema mode: while a screen plays near you, the world around goes darker and the
 * game's own sounds quieter, by {@link ClientConfig#immersion} percent. Eased in and out over a second or two.
 * The picture is drawn without the world's light, so it stays bright.
 */
public final class Immersion {

	/** At full immersion: how much of the world's and the sky's light goes (0.95 leaves 5 %) and how much quieter. */
	private static final float MAX_DARKNESS = 0.95F;
	private static final float MAX_QUIETER = 0.85F;

	private static float level;
	private static float soundsRefreshedAt;

	private Immersion() {
	}

	/** Once a client tick. */
	public static void tick(Minecraft mc, boolean watching) {
		float target = watching ? Math.clamp(ClientConfig.get().immersion, 0, 100) / 100F : 0F;
		float step = 0.05F;
		level = target > level ? Math.min(target, level + step) : Math.max(target, level - step * 1.5F);
		// sounds already playing keep their volume until told: refresh them on a real change
		if (Math.abs(level - soundsRefreshedAt) > 0.02F || level == 0F && soundsRefreshedAt != 0F
				|| level == target && soundsRefreshedAt != level) {
			soundsRefreshedAt = level;
			for (SoundSource source : SoundSource.values()) {
				mc.getSoundManager().refreshCategoryVolume(source);
			}
		}
	}

	/** The strongest beat of a screen heard this frame; the camera takes it for its zoom. */
	private static float beatSeen;

	public static void offerBeat(float beat) {
		beatSeen = Math.max(beatSeen, beat);
	}

	/**
	 * How much narrower the view is this frame: up to 1.5 % on a beat, scaled by the game's own FOV effects
	 * setting, never in VR (a changing view in a headset makes people sick).
	 */
	public static float zoom(double fovEffects) {
		float beat = beatSeen;
		beatSeen = 0F;
		if (!ClientConfig.get().beatZoom || beat <= 0F || fovEffects <= 0 || inVr()) {
			return 0F;
		}
		return beat * 0.015F * (float) fovEffects;
	}

	private static Boolean vrKnown;

	/** Vivecraft running in a headset: then no zoom. If it can't be told, assume VR. */
	private static boolean inVr() {
		if (vrKnown == null) {
			vrKnown = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("vivecraft");
		}
		if (!vrKnown) {
			return false;
		}
		try {
			return Class.forName("org.vivecraft.client_vr.VRState").getField("vrRunning").getBoolean(null);
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			return true;
		}
	}

	public static float darkness() {
		return level * MAX_DARKNESS;
	}

	/** Multiplier for the game's sounds; screens play through their own channels and are not touched. */
	public static float soundFactor() {
		return 1F - level * MAX_QUIETER;
	}

	/** Leaving the server: back to normal at once, sounds already playing included. */
	public static void reset() {
		if (level > 0F || soundsRefreshedAt > 0F) {
			level = 0F;
			soundsRefreshedAt = 0F;
			Minecraft mc = Minecraft.getInstance();
			for (SoundSource source : SoundSource.values()) {
				mc.getSoundManager().refreshCategoryVolume(source);
			}
		}
	}
}
