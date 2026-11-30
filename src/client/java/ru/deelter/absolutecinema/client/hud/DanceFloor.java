package ru.deelter.absolutecinema.client.hud;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import ru.deelter.absolutecinema.client.Immersion;

/**
 * The dance floor: light from the screen you watch washes over your view, each edge in the colour of that side
 * of the picture, flashing on the beat and fading towards the middle (a tenth of it reaches the centre).
 * Drawn under the rest of the HUD, a few dozen flat rectangles.
 */
public final class DanceFloor {

	private static final int STRIPS = 24;
	/** Strongest light at an edge, of 255. */
	private static final float MAX_ALPHA = 200F;

	private DanceFloor() {
	}

	public static void extract(GuiGraphicsExtractor graphics) {
		float level = Immersion.danceLevel();
		float[][] colors = Immersion.danceColors();
		if (level < 0.03F || colors == null) {
			return;
		}
		int width = graphics.guiWidth();
		int height = graphics.guiHeight();
		int halfW = width / 2;
		int halfH = height / 2;
		for (int i = 0; i < STRIPS; i++) {
			// from the edge (t = 0) to the middle (t = 1): full, down to a tenth
			float t0 = (float) i / STRIPS;
			float t1 = (float) (i + 1) / STRIPS;
			float strength = level * (1F - 0.9F * t0) * MAX_ALPHA / 2F;
			int x0 = Math.round(halfW * t0);
			int x1 = Math.round(halfW * t1);
			int y0 = Math.round(halfH * t0);
			int y1 = Math.round(halfH * t1);
			graphics.fill(x0, 0, x1, height, color(colors[0], strength));
			graphics.fill(width - x1, 0, width - x0, height, color(colors[1], strength));
			graphics.fill(0, y0, width, y1, color(colors[2], strength));
			graphics.fill(0, height - y1, width, height - y0, color(colors[3], strength));
		}
	}

	private static int color(float[] rgb, float alpha) {
		int a = Math.clamp(Math.round(alpha), 0, 255);
		return a << 24 | Math.round(rgb[0] * 255) << 16 | Math.round(rgb[1] * 255) << 8 | Math.round(rgb[2] * 255);
	}
}
