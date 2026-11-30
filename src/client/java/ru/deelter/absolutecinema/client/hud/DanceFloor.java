package ru.deelter.absolutecinema.client.hud;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import ru.deelter.absolutecinema.client.Immersion;

/**
 * The dance floor: light from the screen you watch washes over your view, each edge in the colour of that side
 * of the picture, flashing on the beat and fading towards the middle (a tenth of it reaches the centre).
 * Drawn under the rest of the HUD, a few dozen flat rectangles.
 */
public final class DanceFloor {

	/** Thin enough that no step shows: a vignette, not a frame. */
	private static final int STRIPS = 64;
	/** How far in from each edge the light reaches, of half the view. */
	private static final float REACH = 0.38F;
	/** The steady haze at an edge, of 255: kept low, the waves carry the beat. */
	private static final float HAZE_ALPHA = 110F;
	/** A wave runs from the edges to a third of the way in over this long, fading as it goes. */
	private static final long WAVE_NANOS = 450_000_000L;
	private static final float WAVE_ALPHA = 230F;

	/** Waves still running: when each started, how strong, and the side colours at that moment. */
	private record Wave(long startNanos, float strength, float[][] colors) {
	}

	private static final java.util.ArrayDeque<Wave> waves = new java.util.ArrayDeque<>();
	private static long lastBeatAt;

	private DanceFloor() {
	}

	public static void extract(GuiGraphicsExtractor graphics) {
		float level = Immersion.danceLevel();
		float[][] colors = Immersion.danceColors();
		long now = System.nanoTime();
		float beat = Immersion.danceBeat();
		// a new beat starts a wave from every edge
		if (colors != null && beat > 0.45F && Immersion.danceBeatAt() != lastBeatAt) {
			lastBeatAt = Immersion.danceBeatAt();
			float[][] copy = new float[4][];
			for (int side = 0; side < 4; side++) {
				copy[side] = colors[side].clone();
			}
			waves.addLast(new Wave(now, Math.min(1F, beat), copy));
			while (waves.size() > 6) {
				waves.removeFirst();
			}
		}
		waves.removeIf(wave -> now - wave.startNanos() > WAVE_NANOS);
		flash(graphics, now);
		if ((level < 0.03F || colors == null) && waves.isEmpty()) {
			return;
		}
		int width = graphics.guiWidth();
		int height = graphics.guiHeight();
		int halfW = width / 2;
		int halfH = height / 2;
		if (colors != null && level >= 0.03F) {
			for (int i = 0; i < STRIPS; i++) {
				// from the edge inwards, fading smoothly to nothing: a vignette in the picture's colours
				float t0 = REACH * i / STRIPS;
				float t1 = REACH * (i + 1) / STRIPS;
				float fall = 1F - (t0 + t1) / 2F / REACH;
				float strength = level * fall * fall * fall * HAZE_ALPHA / 2F;
				band(graphics, colors, width, height, halfW, halfH, t0, t1, strength);
			}
		}
		for (Wave wave : waves) {
			float age = (float) (now - wave.startNanos()) / WAVE_NANOS;
			// the front moves in from the edge, a bright band with a soft tail behind it
			float front = age * REACH;
			float fade = (1F - age) * (1F - age) * wave.strength() * WAVE_ALPHA;
			// a soft swell around the front: no hard edge on either side of it
			float halfWidth = 0.06F;
			for (int i = 0; i < 16; i++) {
				float t0 = front - halfWidth + 2 * halfWidth * i / 16F;
				float t1 = t0 + 2 * halfWidth / 16F;
				if (t1 <= 0F) {
					continue;
				}
				float d = ((t0 + t1) / 2F - front) / halfWidth;
				float bell = (float) Math.exp(-d * d * 3F);
				band(graphics, wave.colors(), width, height, halfW, halfH, Math.max(0F, t0), t1, fade * bell / 2F);
			}
		}
	}

	private static final long FLASH_NANOS = 200_000_000L;
	/** At most one flash a second, never more than 65 % opaque: a cut through white, not a strobe. */
	private static final long FLASH_GAP = 1_000_000_000L;
	private static final float FLASH_ALPHA = 165F;
	private static long flashShownFrom;
	private static long flashSeen;

	private static void flash(GuiGraphicsExtractor graphics, long now) {
		if (Immersion.danceLevel() <= 0F && Immersion.danceBeat() <= 0F
				&& ru.deelter.absolutecinema.client.config.ClientConfig.get().audioGlow
				!= ru.deelter.absolutecinema.client.config.ClientConfig.AudioGlow.DANCE) {
			return;
		}
		long at = Immersion.flashAt();
		if (at != flashSeen && now - at < FLASH_NANOS && now - flashShownFrom > FLASH_GAP) {
			flashShownFrom = now;
		}
		flashSeen = at;
		float age = (float) (now - flashShownFrom) / FLASH_NANOS;
		float[] color = Immersion.flashColor();
		if (age >= 1F || color == null) {
			return;
		}
		float alpha = (1F - age) * FLASH_ALPHA;
		graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), color(color, alpha));
	}

	/** One band at depth {@code t0..t1} (0 edge, 1 middle) on all four sides, each in its colour. */
	private static void band(GuiGraphicsExtractor graphics, float[][] colors, int width, int height, int halfW,
	                         int halfH, float t0, float t1, float alpha) {
		int x0 = Math.round(halfW * t0);
		int x1 = Math.max(x0 + 1, Math.round(halfW * t1));
		int y0 = Math.round(halfH * t0);
		int y1 = Math.max(y0 + 1, Math.round(halfH * t1));
		graphics.fill(x0, 0, x1, height, color(colors[0], alpha));
		graphics.fill(width - x1, 0, width - x0, height, color(colors[1], alpha));
		graphics.fill(0, y0, width, y1, color(colors[2], alpha));
		graphics.fill(0, height - y1, width, height - y0, color(colors[3], alpha));
	}

	private static int color(float[] rgb, float alpha) {
		int a = Math.clamp(Math.round(alpha), 0, 255);
		return a << 24 | Math.round(rgb[0] * 255) << 16 | Math.round(rgb[1] * 255) << 8 | Math.round(rgb[2] * 255);
	}
}
