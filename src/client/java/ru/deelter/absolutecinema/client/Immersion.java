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

	/** How immersed the view is now, 0..1, eased. */
	public static float level() {
		return level;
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

	/** The strongest beat of a looked-at screen, gathered while a frame draws, used by the next frame's camera. */
	private static float beatBuilding;
	private static float beatShown;

	/** The dance floor: the looked-at screen's side colours and how strongly they light the view now. */
	private static float[][] danceBuilding;
	private static float danceLevelBuilding;
	private static float[][] danceColors;
	private static float danceLevel;

	public static void offerBeat(float beat) {
		beatBuilding = Math.max(beatBuilding, beat);
	}

	private static float danceBeatBuilding;
	private static long danceBeatAtBuilding;
	private static float danceBeat;
	private static long danceBeatAt;

	/** The looked-at screen's colours, its steady level, its current beat and when that beat began. */
	public static void offerDance(float[][] colors, float level, float beat, long beatAt) {
		if (level > danceLevelBuilding || beat > danceBeatBuilding) {
			danceLevelBuilding = Math.max(danceLevelBuilding, level);
			danceBuilding = colors;
			danceBeatBuilding = beat;
			danceBeatAtBuilding = beatAt;
		}
	}

	private static long flashAtBuilding;
	private static float[] flashColorBuilding;
	private static long flashAt;
	private static float[] flashColor;

	/** A flash seen on the looked-at screen. */
	public static void offerFlash(long at, float[] color) {
		if (at > flashAtBuilding) {
			flashAtBuilding = at;
			flashColorBuilding = color.clone();
		}
	}

	public static long flashAt() {
		return flashAt;
	}

	public static float[] flashColor() {
		return flashColor;
	}

	public static float danceBeat() {
		return ClientConfig.get().audioGlow == ClientConfig.AudioGlow.DANCE ? danceBeat : 0F;
	}

	public static long danceBeatAt() {
		return danceBeatAt;
	}

	/** Start of drawing the screens: what the last frame gathered becomes what the camera and the HUD use. */
	public static void frame() {
		beatShown = beatBuilding;
		beatBuilding = 0F;
		danceColors = danceBuilding;
		danceLevel = danceLevelBuilding;
		danceBeat = danceBeatBuilding;
		if (flashAtBuilding > flashAt) {
			flashAt = flashAtBuilding;
			flashColor = flashColorBuilding;
		}
		danceBeatAt = danceBeatAtBuilding;
		danceBuilding = null;
		danceLevelBuilding = 0F;
		danceBeatBuilding = 0F;
	}

	public static float danceLevel() {
		return ClientConfig.get().audioGlow == ClientConfig.AudioGlow.DANCE ? danceLevel : 0F;
	}

	public static float[][] danceColors() {
		return danceColors;
	}

	/** How much narrower the view is now: up to 4 % on a beat, when the option is on. */
	public static float zoom() {
		return ClientConfig.get().beatZoom ? beatShown * 0.04F : 0F;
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
