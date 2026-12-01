package ru.deelter.absolutecinema.client.hud;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import ru.deelter.absolutecinema.client.Immersion;

/**
 * The dance floor: light from the screen you watch washes over your view, each edge in the colour of that side
 * of the picture, flashing on the beat and fading towards the middle (a tenth of it reaches the centre).
 * Drawn under the rest of the HUD, a few dozen flat rectangles.
 */
public final class DanceFloor {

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
		boolean dance = ru.deelter.absolutecinema.client.config.ClientConfig.get().audioGlow
				== ru.deelter.absolutecinema.client.config.ClientConfig.AudioGlow.DANCE;
		if (!dance || colors == null && waves.isEmpty()) {
			return;
		}
		int width = graphics.guiWidth();
		int height = graphics.guiHeight();
		float[][] base = colors != null ? colors : waves.isEmpty() ? null : waves.getLast().colors();
		if (base == null) {
			return;
		}
		// how much the light swells now: the music's level, plus a quick swell on each beat
		float swell = 0F;
		for (Wave wave : waves) {
			float age = (float) (now - wave.startNanos()) / WAVE_NANOS;
			if (age < 1F) {
				swell = Math.max(swell, (1F - age) * (1F - age) * wave.strength());
			}
		}
		// steady while a screen is heard, like the glow around it; a small jump on each beat
		float strength = Math.min(1F, (colors != null ? 0.55F : 0F) + swell * 0.3F);
		if (strength < 0.02F) {
			return;
		}
		float[][] light = new float[4][];
		for (int side = 0; side < 4; side++) {
			light[side] = bright(base[side]);
		}
		// one smooth field: narrow columns, each a vertical gradient between a few rows. Each grid point is
		// worked out once a frame and shared by the two cells it borders; the clear middle costs nothing.
		for (int c = 0; c < COLUMNS; c++) {
			int x0 = width * c / COLUMNS;
			int x1 = width * (c + 1) / COLUMNS;
			float x = (c + 0.5F) / COLUMNS;
			int top = field(light, x, 0F, strength, swell, now);
			for (int r = 0; r < ROWS; r++) {
				int bottom = field(light, x, (float) (r + 1) / ROWS, strength, swell, now);
				if ((top >>> 24) != 0 || (bottom >>> 24) != 0) {
					graphics.fillGradient(x0, height * r / ROWS, x1, height * (r + 1) / ROWS, top, bottom);
				}
				top = bottom;
			}
		}
	}

	private static final int COLUMNS = 112;
	private static final int ROWS = 14;
	/** Strongest light at an edge, of 255: a glow on the world, not a curtain. */
	private static final float EDGE_ALPHA = 115F;

	/** Light, not shade: the side's hue at a good brightness, so a dark picture still glows. */
	private static float[] bright(float[] rgb) {
		float max = Math.max(rgb[0], Math.max(rgb[1], rgb[2]));
		if (max < 0.02F) {
			return new float[]{0.6F, 0.6F, 0.7F};
		}
		float k = 0.95F / max;
		return new float[]{rgb[0] * k, rgb[1] * k, rgb[2] * k};
	}

	/**
	 * Light hugging the edges of the view like a TV's ambient light: colour mixed from the picture's four
	 * sides by nearness, strongest at the edges and corners, fading in over a band that widens on a beat,
	 * with a slow ripple running along the edges. The middle stays clear.
	 */
	private static int field(float[][] colors, float x, float y, float strength, float swell, long now) {
		// distance to the nearest edge, the screen's aspect taken into account; corners are near two edges
		float ex = Math.min(x, 1F - x) * 1.6F;
		float ey = Math.min(y, 1F - y);
		float reach = 0.16F + 0.05F * swell;
		if (ex > reach && ey > reach) {
			return 0;
		}
		float edge = (float) Math.sqrt(1F / (1F / Math.max(ex * ex, 1e-6F) + 1F / Math.max(ey * ey, 1e-6F)));
		float glow = 1F - smooth(edge / reach);
		if (glow <= 0F) {
			return 0;
		}
		float wl = (1F - x) * (1F - x), wr = x * x, wt = (1F - y) * (1F - y), wb = y * y;
		wl *= wl;
		wr *= wr;
		wt *= wt;
		wb *= wb;
		float sum = wl + wr + wt + wb;
		float red = (colors[0][0] * wl + colors[1][0] * wr + colors[2][0] * wt + colors[3][0] * wb) / sum;
		float green = (colors[0][1] * wl + colors[1][1] * wr + colors[2][1] * wt + colors[3][1] * wb) / sum;
		float blue = (colors[0][2] * wl + colors[1][2] * wr + colors[2][2] * wt + colors[3][2] * wb) / sum;
		// a slow ripple along the edges, so the light lives
		double t = now / 1e9;
		float along = x + y;
		float ripple = 0.8F + 0.2F * (float) Math.sin(along * 14 + t * 2.2) * (float) Math.sin(along * 5 - t * 1.3);
		int a = Math.clamp(Math.round(glow * ripple * strength * EDGE_ALPHA), 0, 255);
		return a << 24 | Math.round(red * 255) << 16 | Math.round(green * 255) << 8 | Math.round(blue * 255);
	}

	private static float smooth(float t) {
		float c = Math.clamp(t, 0F, 1F);
		return c * c * (3F - 2F * c);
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

	private static int color(float[] rgb, float alpha) {
		int a = Math.clamp(Math.round(alpha), 0, 255);
		return a << 24 | Math.round(rgb[0] * 255) << 16 | Math.round(rgb[1] * 255) << 8 | Math.round(rgb[2] * 255);
	}
}
