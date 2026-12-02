package ru.deelter.absolutecinema.client.hud;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import ru.deelter.absolutecinema.client.config.ClientConfig;
import ru.deelter.absolutecinema.client.screen.ClientScreen;
import ru.deelter.absolutecinema.client.screen.ScreenRegistry;
import ru.deelter.absolutecinema.sync.Phase;

import java.util.UUID;

/**
 * A bar above the hotbar for the screen you watch: where the video is, and the heads of everyone watching at the
 * place they really are. A head that lags behind is easy to spot; a dim head is still downloading.
 */
public final class TimelineHud {

	private static final int BACKGROUND = 0xA0000000;
	private static final int TRACK = 0xFF3A342E;
	private static final int FILL = 0xFFFFD700;
	private static final int TEXT = 0xFFC7B9A6;
	private static final int ACCENT = 0xFFFFD700;
	private static final int LATE = 0xFFEA4B3C;
	private static final long LATE_NANOS = 2_000_000_000L;
	private static final int HEAD = 6;

	private TimelineHud() {
	}

	public static void extract(GuiGraphicsExtractor graphics) {
		Minecraft mc = Minecraft.getInstance();
		ClientConfig config = ClientConfig.get();
		if (mc.player == null || config.timeline == ClientConfig.TimelineMode.OFF || config.timelineInWorld) {
			return;
		}
		ClientScreen screen = focus(mc, config);
		if (screen == null || screen.media == null || screen.media.durationNanos() <= 0) {
			return;
		}
		long duration = screen.media.durationNanos();
		long own = screen.player() != null ? screen.player().position() : 0;

		int screenWidth = mc.getWindow().getGuiScaledWidth();
		int screenHeight = mc.getWindow().getGuiScaledHeight();
		int width = Math.min(140, screenWidth - 40);
		int left = (screenWidth - width) / 2;
		int barY = screenHeight - 58;
		graphics.fill(left - 3, barY - 11, left + width + 3, barY + 10, BACKGROUND);

		// the title is on the screen already: only the time here
		String time = format(own) + " / " + format(duration);
		graphics.centeredText(mc.font, time, screenWidth / 2, barY - 10, TEXT);

		graphics.fill(left, barY, left + width, barY + 2, TRACK);
		int filled = (int) (width * Math.clamp((double) own / duration, 0.0, 1.0));
		graphics.fill(left, barY, left + filled, barY + 2, FILL);

		UUID self = mc.player.getUUID();
		// the list comes once a second: carried forward by its age while playing, as the others play on too
		long age = screen.phase == Phase.PLAYING
				? Math.clamp(System.nanoTime() - screen.viewersAt, 0, 1_500_000_000L) : 0;
		for (ClientScreen.Viewer viewer : screen.viewers) {
			if (viewer.player().equals(self)) {
				continue;
			}
			long position = Math.min(duration, viewer.positionNanos() + age);
			drawHead(graphics, mc, viewer.player(), position, duration, left, width, barY,
					!viewer.ready(), own - position > LATE_NANOS && screen.phase == Phase.PLAYING);
		}
		drawHead(graphics, mc, self, own, duration, left, width, barY, false, false);
		if (screen.phase == Phase.PAUSED) {
			graphics.text(mc.font, Component.translatable("absolutecinema.hud.paused"), left, barY + 5, TEXT, false);
		}
	}

	private static void drawHead(GuiGraphicsExtractor graphics, Minecraft mc, UUID player, long position, long duration,
	                             int left, int width, int barY, boolean dim, boolean late) {
		PlayerInfo info = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(player);
		if (info == null) {
			return;
		}
		int x = left + (int) (width * Math.clamp((double) position / duration, 0.0, 1.0)) - HEAD / 2;
		int y = barY + 3;
		if (late) {
			graphics.fill(x - 1, y - 1, x + HEAD + 1, y + HEAD + 1, LATE);
		}
		PlayerFaceExtractor.extractRenderState(graphics, info.getSkin(), x, y, HEAD);
		if (dim) {
			graphics.fill(x, y, x + HEAD, y + HEAD, 0x90000000);
		}
	}

	/** The screen the bar is about: looked at, or else the nearest one you can hear. */
	public static ClientScreen focus(Minecraft mc, ClientConfig config) {
		Vec3 eye = mc.player.getEyePosition();
		Vec3 look = mc.player.getViewVector(1F);
		ClientScreen best = null;
		double bestDistance = Double.MAX_VALUE;
		for (ClientScreen screen : ScreenRegistry.INSTANCE.screens()) {
			if (screen.media == null) {
				continue;
			}
			double[] hit = screen.hit(eye, look, 128);
			if (hit != null) {
				return screen;
			}
			if (config.timeline == ClientConfig.TimelineMode.NEAR) {
				double distance = screen.center().distanceToSqr(eye);
				double radius = screen.info.hearRadius();
				if (distance < radius * radius && distance < bestDistance) {
					best = screen;
					bestDistance = distance;
				}
			}
		}
		return best;
	}

	private static String format(long nanos) {
		long total = Math.max(0, nanos / 1_000_000_000L);
		long hours = total / 3600;
		return hours > 0 ? "%d:%02d:%02d".formatted(hours, total / 60 % 60, total % 60)
				: "%d:%02d".formatted(total / 60, total % 60);
	}
}
