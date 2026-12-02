package ru.deelter.absolutecinema.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.client.config.ClientConfig;
import ru.deelter.absolutecinema.client.media.MediaPlayer;
import ru.deelter.absolutecinema.client.media.VideoDecoder;
import ru.deelter.absolutecinema.client.net.ServerLink;
import ru.deelter.absolutecinema.client.screen.Aim;
import ru.deelter.absolutecinema.client.screen.ClientScreen;
import ru.deelter.absolutecinema.client.window.WindowController;
import ru.deelter.absolutecinema.client.screen.ScreenRegistry;
import ru.deelter.absolutecinema.sync.Phase;
import ru.deelter.absolutecinema.sync.ScreenStatus;

/**
 * Draws the screens into the world: the video texture, or a card with the cover and title for music, or what the
 * server is doing while nothing plays. Everything is full bright, a screen gives light, it does not take it.
 */
public final class ScreenRenderer {

	private static final int LIGHT = LightCoordsUtil.FULL_BRIGHT;
	private static final float BORDER = 0.04F;
	private static final float LIFT = 0.004F;
	private static final int ACCENT = 0xFFFFD700;
	private static final int TEXT = 0xFFC7B9A6;
	private static final int ERROR = 0xFFEA4B3C;
	private static final int SERVER_FRAME = 0xFF8A6A12;
	private static final int PLAYER_FRAME = 0xFF2E2E34;
	private static Identifier white;
	/** The own screen whose handle the crosshair is on, found once per frame. */
	private static ClientScreen aimedHandle;
	/** Drawing a screen that is partly inside blocks: no depth test for it. */
	private static boolean seeThrough;

	private ScreenRenderer() {
	}

	public static void render(SubmitNodeCollector output, Vec3 camera, PoseStack poseStack, ServerLink link) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return;
		}
		ensureWhite();
		double maxDistance = mc.options.getEffectiveRenderDistance() * 16.0 + 32;
		aimedHandle = Aim.handle(mc, 16);
		ru.deelter.absolutecinema.client.Immersion.frame();
		long now = System.nanoTime();
		// new frames first, for every screen: a mirror in view needs its main screen's picture even if that is not
		for (ClientScreen screen : ScreenRegistry.INSTANCE.screens()) {
			MediaPlayer player = screen.player();
			if (player != null && !player.audioOnly()) {
				VideoDecoder.Frame frame = player.frame();
				if (frame != null) {
					ScreenTextures.upload(screen, frame, player.width(), player.height());
					player.recycle(frame);
				}
			}
		}
		for (ClientScreen screen : ScreenRegistry.INSTANCE.screens()) {
			if (screen.center().distanceToSqr(camera) > maxDistance * maxDistance) {
				continue;
			}
			ClientScreen shown = ScreenRegistry.INSTANCE.content(screen);
			if (shown.media != null && shown.media.audioOnly() && link.relay() != null) {
				ScreenTextures.requestCover(shown, link.relay());
			}
			poseStack.pushPose();
			poseStack.translate(screen.info.x() - camera.x, screen.info.y() - camera.y, screen.info.z() - camera.z);
			poseStack.mulPose(new Matrix4f().rotation(turn(screen)));
			seeThrough = screen.inBlocks;
			float pop = appear(screen, now) * pulse(screen, now);
			poseStack.scale(pop, pop, pop);
			draw(screen, output, poseStack, mc.font);
			poseStack.popPose();
		}
		seeThrough = false;
		ru.deelter.absolutecinema.client.game.BeatSaber.render(output, camera, poseStack);
		for (ClientScreen screen : ScreenRegistry.INSTANCE.vanishing()) {
			seeThrough = false;
			poseStack.pushPose();
			poseStack.translate(screen.info.x() - camera.x, screen.info.y() - camera.y, screen.info.z() - camera.z);
			poseStack.mulPose(new Matrix4f().rotation(turn(screen)));
			float shrink = 1F - Math.clamp((now - screen.vanishNanos) / (float) ScreenRegistry.VANISH_NANOS, 0F, 1F);
			poseStack.scale(shrink, shrink, shrink);
			frame(screen, output, poseStack);
			poseStack.popPose();
		}
	}

	private static void draw(ClientScreen screen, SubmitNodeCollector output, PoseStack pose, Font font) {
		float w = screen.info.width() / 2F;
		float h = screen.info.height() / 2F;
		frame(screen, output, pose);
		ClientScreen own = screen;
		// a mirror draws its main screen's picture, timeline and status in its own frame
		screen = ScreenRegistry.INSTANCE.content(own);
		label(screen, output, pose, font, w, h);
		handle(own, output, pose, h);
		float curve = own.info.curve();
		boolean video = screen.videoTexture != null && screen.media != null && !screen.media.audioOnly()
				&& screen.phase != Phase.IDLE;
		if (video) {
			surface(output, pose, screen.videoTexture, w, h, curve, 0, 0xFFFFFFFF, false);
		} else {
			surface(output, pose, white, w, h, curve, 0, 0xFF101012, false);
			if (screen.media != null && screen.media.audioOnly()) {
				pose.pushPose();
				pose.translate(0F, 0F, curveDepth(screen));
				musicCard(screen, output, pose, font, w, h);
				pose.popPose();
			} else if (screen.media == null && ClientConfig.get().screenLabels) {
				text(output, pose, font, Component.literal(own.info.name()), 0, 0, h * 0.18F, ACCENT, true);
			}
		}
		if (screen.media != null && screen.media.live() && screen.phase != Phase.IDLE) {
			liveBadge(output, pose, font, w, h);
		}
		// flat cards stand in front of a curved screen's edges, so nothing of them hides behind the curve
		pose.pushPose();
		pose.translate(0F, 0F, curveDepth(screen));
		endCard(screen, output, pose, font, w, h);
		statusLine(screen, output, pose, font, w, h);
		pose.popPose();
		pauseSign(own, screen, output, pose, w, h);
		glow(own, screen, output, pose, w, h);
	}

	/**
	 * The end of a video, made plain: in its last seconds a small "Up next" card in the corner (when something is
	 * queued); once it ended, the picture dims under "Up next: …" or "The end". The next video loads meanwhile,
	 * with its progress in the status line below.
	 */
	private static void endCard(ClientScreen screen, SubmitNodeCollector output, PoseStack pose, Font font, float w,
	                            float h) {
		if (screen.media == null || screen.media.live()) {
			return;
		}
		String next = screen.queue.isEmpty() ? null : screen.queue.getFirst();
		float size = Math.min(h * 0.11F, w * 0.06F);
		if (screen.phase == Phase.ENDED) {
			quad(output, pose, white, -w, -h, w, h, LIFT, 0xB0000000, false);
			if (next != null) {
				text(output, pose, font, Component.translatable("absolutecinema.screen.up_next"), 0, -size * 1.4F,
						size * 0.8F, TEXT, true);
				textLeftAligned(output, pose, font, next, -w * 0.8F, size * 0.1F, size, ACCENT, w * 1.6F);
			} else {
				text(output, pose, font, Component.translatable("absolutecinema.screen.the_end"), 0, -size / 2F, size,
						TEXT, true);
			}
			return;
		}
		var link = ru.deelter.absolutecinema.client.AbsoluteCinemaClient.link();
		long duration = screen.media.durationNanos();
		if (next == null || screen.phase != Phase.PLAYING || duration <= 0 || link == null || !link.clock().isReady()) {
			return;
		}
		long left = duration - screen.timeline.positionAt(link.clock().toServer(System.nanoTime()));
		if (left > 10_000_000_000L || left < 0) {
			return;
		}
		// bottom right, above the picture's edge
		float cardW = w * 0.7F;
		float cardH = size * 2.4F;
		float x0 = w - cardW - size * 0.4F;
		float y0 = h - cardH - size * 0.4F;
		quad(output, pose, white, x0, y0, x0 + cardW, y0 + cardH, LIFT, 0xC0101012, false);
		long seconds = (left + 999_999_999L) / 1_000_000_000L;
		textLeftAligned(output, pose, font, Component.translatable("absolutecinema.screen.next_in", seconds).getString(),
				x0 + size * 0.4F, y0 + size * 0.3F, size * 0.75F, TEXT, cardW - size * 0.8F);
		textLeftAligned(output, pose, font, next, x0 + size * 0.4F, y0 + size * 1.25F, size * 0.85F, ACCENT,
				cardW - size * 0.8F);
	}

	/**
	 * Glow and beat from the sound, adapted to the track: loudness is taken against its recent peak, so a loud
	 * master (a rap track sits at the top most of the time) still rises and falls instead of staying at full.
	 * A beat is a sharp rise of that level well above the usual rises, at most three or four a second, so a steady heavy
	 * bass under fast hi-hats gives a beat per kick, not a screen stuck at its largest.
	 */
	private static float glowLevel(ClientScreen own, ClientScreen shown, long now) {
		float dt = own.glowFrameAt == 0 ? 0F : Math.min(0.1F, (now - own.glowFrameAt) / 1e9F);
		own.glowFrameAt = now;
		MediaPlayer player = shown.player();
		float raw = player == null || shown.phase != Phase.PLAYING ? 0F : player.level();
		own.peak = Math.max(Math.max(raw, own.peak * (float) Math.exp(-dt * 0.25F)), 0.02F);
		float norm = raw / own.peak;
		float target = raw <= 0F ? 0F : Math.max(0F, (norm - 0.35F) / 0.65F);
		float rate = target > own.glowLevel ? 18F : 3F;
		own.glowLevel += (target - own.glowLevel) * Math.min(1F, dt * rate);
		float rise = Math.max(0F, norm - own.lastNorm);
		own.lastNorm = norm;
		own.riseAverage += (rise - own.riseAverage) * Math.min(1F, dt * 1.2F);
		own.beat *= (float) Math.exp(-dt * 9F);
		if (rise > own.riseAverage * 2.6F + 0.04F && now - own.lastBeatAt > 280_000_000L) {
			own.beat = Math.max(own.beat, Math.min(1F, 0.4F + rise * 3F));
			own.lastBeatAt = now;
		}
		return own.glowLevel;
	}

	/** A small bounce on the beat, when chosen. */
	private static float pulse(ClientScreen screen, long now) {
		var mode = ClientConfig.get().audioGlow;
		if (mode != ClientConfig.AudioGlow.PULSE && mode != ClientConfig.AudioGlow.DANCE) {
			return 1F;
		}
		// a quick swell on each beat that settles again, up to 4 %
		return 1F + screen.beat * 0.04F;
	}

	/**
	 * Light spilling from the screen's edges, the picture's colour, as bright and as wide as the sound is loud.
	 * Eight soft quads: four along the sides, four in the corners, fading out away from the frame.
	 */
	private static void glow(ClientScreen own, ClientScreen shown, SubmitNodeCollector output, PoseStack pose,
	                         float w, float h) {
		long now = System.nanoTime();
		float level = glowLevel(own, shown, now);
		// a screen you hear and look at may zoom the view on its beat
		var player = Minecraft.getInstance().player;
		if (player != null && own.center().distanceTo(player.getEyePosition()) <= own.info.hearRadius()) {
			ru.deelter.absolutecinema.client.game.BeatSaber.offerPlayer(shown.player(),
					own.center().distanceTo(player.getEyePosition()), own.glowLevel);
		}
		if (player != null) {
			net.minecraft.world.phys.Vec3 eye = player.getEyePosition();
			net.minecraft.world.phys.Vec3 toScreen = own.center().subtract(eye);
			double distance = toScreen.length();
			boolean lookedAt = distance > 0.01
					&& toScreen.scale(1 / distance).dot(player.getViewVector(1F)) > 0.82; // within about 35 degrees
			if (lookedAt && distance <= own.info.hearRadius()) {
				ru.deelter.absolutecinema.client.Immersion.offerBeat(own.beat);
			}
			// the dance floor lights everyone within hearing, wherever they look
			if (distance <= own.info.hearRadius()) {
				ru.deelter.absolutecinema.client.Immersion.offerDance(shown.sideColors,
						Math.min(1F, own.glowLevel * 0.35F + own.beat * 0.4F), own.beat, own.lastBeatAt);
				if (shown.flashAt != 0) {
					ru.deelter.absolutecinema.client.Immersion.offerFlash(shown.flashAt, shown.flashColor);
				}
			}
		}
		if (ClientConfig.get().audioGlow == ClientConfig.AudioGlow.OFF || level < 0.02F) {
			return;
		}
		float[] c = shown.media != null && shown.media.audioOnly() ? new float[]{1F, 0.84F, 0F} : shown.glowColor;
		// light adds to what is behind it: the colour, as strong as the sound, fading to nothing outwards.
		// Square root: quiet passages still glow a little, loud ones a lot
		float k = (float) Math.sqrt(Math.min(1F, level)) * 0.9F;
		int rgb = Math.round(c[0] * 255) << 16 | Math.round(c[1] * 255) << 8 | Math.round(c[2] * 255);
		int inner = Math.round(k * 255) << 24 | rgb;
		int outer = rgb;
		float x = w + BORDER;
		float y = h + BORDER;
		float spread = Math.min(w, h) * (0.15F + 0.5F * level);
		// on the screen's plane, outside the frame: a screen hangs close to a wall, anything behind it is in the blocks
		float z = LIFT;
		// sides: inner edge bright, outer edge clear (y measured downward, as in quad)
		gradient(output, pose, -x, -y - spread, x, -y, z, outer, outer, inner, inner);
		gradient(output, pose, -x, y, x, y + spread, z, inner, inner, outer, outer);
		gradient(output, pose, -x - spread, -y, -x, y, z, outer, inner, inner, outer);
		gradient(output, pose, x, -y, x + spread, y, z, inner, outer, outer, inner);
		// corners: only the corner touching the frame is lit
		gradient(output, pose, -x - spread, -y - spread, -x, -y, z, outer, outer, inner, outer);
		gradient(output, pose, x, -y - spread, x + spread, -y, z, outer, outer, outer, inner);
		gradient(output, pose, -x - spread, y, -x, y + spread, z, outer, inner, outer, outer);
		gradient(output, pose, x, y, x + spread, y + spread, z, inner, outer, outer, outer);
	}

	/**
	 * A quad with a colour per corner: top-left, top-right, bottom-right, bottom-left ({@code y} downward, as in
	 * {@link #quad}). Both faces, so it shows from behind too.
	 */
	private static void gradient(SubmitNodeCollector output, PoseStack pose, float x0, float y0, float x1, float y1,
	                             float z, int topLeft, int topRight, int bottomRight, int bottomLeft) {
		float top = -y0;
		float bottom = -y1;
		// additive, like lightning: colour times alpha is added, so it lights a dark wall and a bright one alike
		output.submitCustomGeometry(pose, RenderTypes.lightning(),
				(matrix, consumer) -> {
					vertex(consumer, matrix, x0, bottom, z, 0, 1, bottomLeft);
					vertex(consumer, matrix, x1, bottom, z, 1, 1, bottomRight);
					vertex(consumer, matrix, x1, top, z, 1, 0, topRight);
					vertex(consumer, matrix, x0, top, z, 0, 0, topLeft);
					vertex(consumer, matrix, x0, top, z, 0, 0, topLeft);
					vertex(consumer, matrix, x1, top, z, 1, 0, topRight);
					vertex(consumer, matrix, x1, bottom, z, 1, 1, bottomRight);
					vertex(consumer, matrix, x0, bottom, z, 0, 1, bottomLeft);
				});
	}

	/**
	 * A play sign floating in front of a paused screen: a thick 3D triangle that pops in, sways a little and
	 * shrinks away when playback goes on. Drawn per screen, so a mirror gets its own.
	 */
	private static void pauseSign(ClientScreen own, ClientScreen shown, SubmitNodeCollector output, PoseStack pose,
	                              float w, float h) {
		long now = System.nanoTime();
		float dt = own.pauseFrameAt == 0 ? 0F : Math.min(0.1F, (now - own.pauseFrameAt) / 1e9F);
		own.pauseFrameAt = now;
		boolean paused = shown.media != null && shown.phase == Phase.PAUSED && !shown.media.audioOnly();
		own.pauseShown = Math.clamp(own.pauseShown + (paused ? dt * 4F : -dt * 6F), 0F, 1F);
		if (own.pauseShown <= 0F) {
			return;
		}
		float t = own.pauseShown;
		// overshoot on the way in, plain shrink on the way out
		float c = 1.70158F;
		float pop = paused ? 1F + (c + 1F) * (float) Math.pow(t - 1F, 3) + c * (float) Math.pow(t - 1F, 2) : t;
		float size = Math.min(w, h) * 0.45F * pop;
		double seconds = now / 1e9;
		float depth = size * 0.22F;
		pose.pushPose();
		pose.translate(0F, (float) Math.sin(seconds * 2.0) * size * 0.04F, curveDepth(own) + size * 0.6F);
		pose.mulPose(new Matrix4f().rotationY((float) Math.sin(seconds * 1.3) * 0.35F));
		int alpha = Math.round(t * 255F) << 24;
		// the sides: layers from back to front, darker behind, so it reads as a solid piece
		int layers = 8;
		for (int i = 0; i <= layers; i++) {
			float z = -depth + depth * i / layers;
			int color = i == layers ? alpha | 0xFFFFFF : alpha | (i == 0 ? 0x8A6E00 : 0xB89200);
			triangle(output, pose, size, z, color);
		}
		pose.popPose();
	}

	/** A triangle pointing right, centered on the origin, seen from both sides. */
	private static void triangle(SubmitNodeCollector output, PoseStack pose, float size, float z, int argb) {
		float left = -size * 0.38F;
		float right = size * 0.5F;
		float half = size * 0.5F;
		output.submitCustomGeometry(pose, seeThrough ? RenderTypes.textSeeThrough(white) : RenderTypes.text(white),
				(matrix, consumer) -> {
					vertex(consumer, matrix, left, -half, z, 0, 1, argb);
					vertex(consumer, matrix, right, 0, z, 1, 0.5F, argb);
					vertex(consumer, matrix, right, 0, z, 1, 0.5F, argb);
					vertex(consumer, matrix, left, half, z, 0, 0, argb);
					vertex(consumer, matrix, left, half, z, 0, 0, argb);
					vertex(consumer, matrix, right, 0, z, 1, 0.5F, argb);
					vertex(consumer, matrix, right, 0, z, 1, 0.5F, argb);
					vertex(consumer, matrix, left, -half, z, 0, 1, argb);
				});
	}

	private static void musicCard(ClientScreen screen, SubmitNodeCollector output, PoseStack pose, Font font,
	                              float w, float h) {
		float pad = h * 0.15F;
		float cover = Math.min(h * 2F - pad * 2F, w * 0.9F);
		float left = -w + pad;
		if (screen.coverTexture != null) {
			quad(output, pose, screen.coverTexture, left, -cover / 2F, left + cover, cover / 2F, LIFT, 0xFFFFFFFF, false);
		} else {
			quad(output, pose, white, left, -cover / 2F, left + cover, cover / 2F, LIFT, 0xFF2A2622, false);
		}
		float textLeft = left + cover + pad;
		float textWidth = w - pad - textLeft;
		if (textWidth <= 0.05F) {
			return;
		}
		float size = Math.min(h * 0.16F, textWidth / 12F);
		textLeftAligned(output, pose, font, screen.media.title(), textLeft, -size * 1.2F, size, ACCENT, textWidth);
		textLeftAligned(output, pose, font, screen.media.artist(), textLeft, size * 0.3F, size * 0.8F, TEXT, textWidth);
		MediaPlayer player = screen.player();
		long duration = screen.media.durationNanos();
		if (player != null && duration > 0) {
			float share = Math.clamp((float) player.position() / duration, 0F, 1F);
			float barY = size * 1.6F;
			float barH = Math.max(0.02F, size * 0.15F);
			quad(output, pose, white, textLeft, barY, textLeft + textWidth, barY + barH, LIFT, 0xFF3A342E, false);
			quad(output, pose, white, textLeft, barY, textLeft + textWidth * share, barY + barH, LIFT * 2, ACCENT,
					false);
		}
	}

	private static void statusLine(ClientScreen screen, SubmitNodeCollector output, PoseStack pose, Font font,
	                               float w, float h) {
		Component message = null;
		float progress = -1;
		int color = TEXT;
		switch (screen.status) {
			case DOWNLOADING -> {
				message = Component.translatable("absolutecinema.status.downloading",
						Math.round(screen.statusProgress * 100));
				progress = screen.statusProgress;
			}
			case CONVERTING -> message = Component.translatable("absolutecinema.status.converting");
			case BUFFERING -> {
				float own = screen.download() == null ? 0F : screen.download().progress();
				message = Component.translatable("absolutecinema.status.buffering", Math.round(own * 100),
						Math.round(screen.statusProgress * 100));
				progress = own;
			}
			case FAILED -> {
				message = Component.translatable("absolutecinema.status.failed");
				color = ERROR;
			}
			default -> {
				var link = ru.deelter.absolutecinema.client.AbsoluteCinemaClient.link();
				if (screen.media != null && link != null && link.isConnected() && link.decoder() == null
						&& ClientConfig.get().playback) {
					// the first time on a server: FFmpeg (a big download) comes before any picture or sound.
					// Without saying so the screen just looks broken.
					if (link.decoderError() != null) {
						message = Component.translatable("absolutecinema.status.decoder_retry");
						color = ERROR;
					} else {
						progress = ru.deelter.absolutecinema.client.net.NativeInstaller.progress();
						message = progress >= 0
								? Component.translatable("absolutecinema.status.decoder_progress",
										Math.round(progress * 100))
								: Component.translatable("absolutecinema.status.decoder_wait");
					}
				} else if (screen.media != null && screen.player() != null && screen.player().error() != null) {
					message = Component.translatable("absolutecinema.status.decoder_failed");
					color = ERROR;
				} else if (screen.media != null && screen.phase != Phase.IDLE && screen.player() == null
						&& !ClientConfig.get().playback) {
					message = Component.translatable("absolutecinema.status.playback_off");
				}
			}
		}
		if (message == null) {
			return;
		}
		float size = Math.min(h * 0.1F, w * 0.06F);
		float y = h - size * 2.2F;
		// above the dimmed end picture and the idle card (both at LIFT): at the same depth the strip flickered
		quad(output, pose, white, -w, y - size * 0.6F, w, h, LIFT * 2, 0xC0000000, false);
		text(output, pose, font, message, 0, y, size, color, false);
		if (progress >= 0) {
			float barH = Math.max(0.015F, size * 0.18F);
			quad(output, pose, white, -w, h - barH, -w + 2 * w * Math.clamp(progress, 0F, 1F), h, LIFT * 2.5F, ACCENT,
					false);
		}
	}


	/** A red "● LIVE" in the top left corner of a screen showing a live stream. */
	private static void liveBadge(SubmitNodeCollector output, PoseStack pose, Font font, float w, float h) {
		float size = Math.clamp(h * 0.08F, 0.05F, 0.4F);
		Component text = Component.translatable("absolutecinema.live");
		float width = font.width(text) * size / font.lineHeight;
		float x = -w + size * 0.6F;
		float y = -h + size * 0.6F;
		quad(output, pose, white, x - size * 0.3F, y - size * 0.2F, x + width + size * 0.3F, y + size * 1.1F, LIFT * 2,
				0xD0B3261E, false);
		pose.pushPose();
		pose.translate(width / 2F, 0F, 0F);
		text(output, pose, font, text, x, y, size, 0xFFFFFFFF, false);
		pose.popPose();
	}

	/** How far the edges of a curved screen come forward of its middle. */
	private static float curveDepth(ClientScreen screen) {
		float curve = screen.info.curve();
		if (curve < 1F) {
			return 0F;
		}
		double angle = Math.toRadians(curve);
		double radius = screen.info.width() / angle;
		return (float) (radius * (1 - Math.cos(angle / 2)));
	}

	private static Quaternionf turn(ClientScreen screen) {
		return new Quaternionf()
				.rotationY((float) Math.toRadians(-screen.info.yaw()))
				.rotateX((float) Math.toRadians(screen.info.pitch()));
	}

	/** Pops in over 0.35 s with a little overshoot, for screens put up while you watch. */
	private static float appear(ClientScreen screen, long now) {
		if (screen.appearNanos == 0) {
			return 1F;
		}
		float t = (now - screen.appearNanos) / 350_000_000F;
		if (t >= 1F) {
			screen.appearNanos = 0;
			return 1F;
		}
		float c = 1.70158F;
		float x = t - 1F;
		return Math.max(0.01F, 1F + (c + 1F) * x * x * x + c * x * x);
	}

	/** The frame behind the picture, seen from both sides: gold for the server's screens, grey for players'. */
	private static void frame(ClientScreen screen, SubmitNodeCollector output, PoseStack pose) {
		float w = screen.info.width() / 2F + BORDER;
		float h = screen.info.height() / 2F + BORDER;
		int color = screen.info.personal() ? PLAYER_FRAME : SERVER_FRAME;
		// bent on the screen's own radius: the same angle on a wider frame would stand out in front of the screen
		float curve = screen.info.curve() * w / (screen.info.width() / 2F);
		surface(output, pose, white, w, h, curve, -LIFT, color, false);
		surface(output, pose, white, w, h, curve, -LIFT * 2, 0xFF0A0A0A, true);
	}

	/** The pill under your own screen to take it by, lit up while aimed at or carried. */
	private static void handle(ClientScreen screen, SubmitNodeCollector output, PoseStack pose, float h) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || !mc.player.getUUID().equals(screen.info.owner())) {
			return;
		}
		long now = System.nanoTime();
		boolean lit = WindowController.INSTANCE.holds(screen) || aimedHandle == screen;
		if (lit && screen.handleHoverNanos == 0) {
			screen.handleHoverNanos = now;
		} else if (!lit) {
			screen.handleHoverNanos = 0;
		}
		// glow eases in and out instead of switching
		screen.handleGlow += ((lit ? 1F : 0F) - screen.handleGlow) * 0.25F;
		// on hover it hops up once and settles: it says "take me"
		float hop = 0F;
		if (screen.handleHoverNanos != 0) {
			float t = (now - screen.handleHoverNanos) / 1e9F;
			hop = (float) (Math.abs(Math.sin(t * Math.PI * 3.0)) * Math.exp(-t * 5.0)) * 0.06F;
		}
		float glow = screen.handleGlow;
		float half = screen.handleWidth() / 2F * (1F + 0.15F * glow);
		float thick = ClientScreen.HANDLE_HEIGHT * (1F + 0.3F * glow);
		float top = h + screen.handleGap() - hop;
		float bottom = top + thick;
		int color = lerpColor(0xB0D8D8DC, ACCENT, glow);
		quad(output, pose, white, -half, top, half, bottom, 0, color, false);
		quad(output, pose, white, -half, top, half, bottom, -LIFT, color, true);
	}

	private static int lerpColor(int from, int to, float t) {
		int result = 0;
		for (int shift = 0; shift < 32; shift += 8) {
			int a = from >>> shift & 0xFF;
			int b = to >>> shift & 0xFF;
			result |= Math.round(a + (b - a) * t) << shift;
		}
		return result;
	}

	/**
	 * The row under the screen: the bar with where the film is and every viewer's head on it (when near and the
	 * bar is not in the HUD), the time on the left, and whose screen it is on the right. Nothing sits over the top
	 * edge, so a screen can reach the ceiling.
	 */
	private static void label(ClientScreen screen, SubmitNodeCollector output, PoseStack pose, Font font, float w,
	                          float h) {
		Minecraft mc = Minecraft.getInstance();
		ClientConfig config = ClientConfig.get();
		float head = screen.barHead();
		float barTop = h + BORDER + 0.05F;
		float thick = Math.max(0.02F, head * 0.22F);
		// the text keeps its own size: smaller heads must not make the time unreadable
		float textSize = Math.clamp(screen.info.height() * 0.045F, 0.05F, 0.2F);
		float textY = barTop + head * 1.1F;
		pose.pushPose();
		pose.translate(0F, 0F, curveDepth(screen));
		long duration = screen.media == null ? 0 : screen.media.durationNanos();
		boolean near = mc.player != null && screen.center().distanceToSqr(mc.player.getEyePosition())
				<= (double) screen.info.hearRadius() * screen.info.hearRadius();
		if (config.timelineInWorld && duration > 0 && near && screen.phase != Phase.IDLE) {
			long own = screen.player() != null ? screen.player().position() : screen.timeline.anchorPositionNanos();
			float share = Math.clamp((float) own / duration, 0F, 1F);
			float centerY = barTop + head / 2F;
			quad(output, pose, white, -w, centerY - thick / 2F, w, centerY + thick / 2F, LIFT, 0xE03A342E, false);
			quad(output, pose, white, -w, centerY - thick / 2F, -w + 2 * w * share, centerY + thick / 2F, LIFT * 2,
					ACCENT, false);
			java.util.UUID self = mc.player.getUUID();
			float selfX = -w + 2 * w * share;
			long nowNanos = System.nanoTime();
			float frame = screen.headFrameAt == 0 ? 0F : Math.min(0.1F, (nowNanos - screen.headFrameAt) / 1e9F);
			screen.headFrameAt = nowNanos;
			// positions come a few times a second: move each head on by the time since, and ease it there
			long since = screen.viewersAt == 0 ? 0 : nowNanos - screen.viewersAt;
			float ease = Math.min(1F, frame * 8F);
			java.util.Set<java.util.UUID> present = new java.util.HashSet<>();
			// heads that would cover each other stack two high, the rest show as "+N"; each has its own depth
			java.util.List<float[]> placed = new java.util.ArrayList<>();
			placed.add(new float[]{selfX, 0, 0});
			int layer = 1;
			for (ClientScreen.Viewer viewer : screen.viewers) {
				if (viewer.player().equals(self)) {
					continue;
				}
				present.add(viewer.player());
				long at = viewer.positionNanos() + (screen.phase == Phase.PLAYING && viewer.ready() ? since : 0);
				float target = -w + 2 * w * Math.clamp((float) at / duration, 0F, 1F);
				Float shown = screen.headShown.get(viewer.player());
				float x = shown == null || Math.abs(shown - target) > w * 0.5F ? target : shown + (target - shown) * ease;
				screen.headShown.put(viewer.player(), x);
				int row = -1;
				for (int candidate = 0; candidate < 2 && row < 0; candidate++) {
					boolean taken = false;
					for (float[] other : placed) {
						if (other[1] == candidate && Math.abs(other[0] - x) < head * 1.1F) {
							taken = true;
							break;
						}
					}
					if (!taken) {
						row = candidate;
					}
				}
				if (row < 0) {
					float[] nearest = placed.getFirst();
					for (float[] other : placed) {
						if (other[1] == 1 && Math.abs(other[0] - x) < Math.abs(nearest[0] - x)) {
							nearest = other;
						}
					}
					nearest[2]++;
					continue;
				}
				placed.add(new float[]{x, row, 0});
				boolean late = own - at > 2_000_000_000L && screen.phase == Phase.PLAYING;
				face(output, pose, viewer.player(), x, centerY - row * head * 1.2F, head, late ? ERROR : 0,
						!viewer.ready(), layer++);
			}
			screen.headShown.keySet().retainAll(present);
			float badge = head * 0.5F;
			for (float[] spot : placed) {
				if (spot[2] > 0) {
					textLeftAligned(output, pose, font, "+" + (int) spot[2], spot[0] + head * 0.6F,
							centerY - spot[1] * head * 1.2F - badge / 2F, badge, TEXT, w);
				}
			}
			face(output, pose, self, selfX, centerY, head * 1.15F, ACCENT, false, layer);
			textLeftAligned(output, pose, font, time(own) + " / " + time(duration), -w, textY, textSize, TEXT, w);
		}
		if (config.screenLabels) {
			String name = screen.info.personal() ? screen.info.ownerName() : "★ " + screen.info.name();
			float scale = textSize / font.lineHeight;
			float width = font.width(name) * scale;
			textLeftAligned(output, pose, font, name, w - width, textY, textSize,
					screen.info.personal() ? TEXT : ACCENT, w);
		}
		String leaving = leavingText(screen);
		if (leaving != null) {
			// the owner left: everyone sees when it goes, and may take it over from its menu
			textLeftAligned(output, pose, font, leaving, -w, textY + textSize * 1.4F, textSize, ERROR, w * 2);
		}
		pose.popPose();
	}

	/** "Goes away in 4 min" for a player's screen whose owner left, else null. */
	public static String leavingText(ClientScreen screen) {
		var link = ru.deelter.absolutecinema.client.AbsoluteCinemaClient.link();
		if (screen.info.goneAtNanos() <= 0 || link == null || !link.clock().isReady()) {
			return null;
		}
		long left = Math.max(0, screen.info.goneAtNanos() - link.clock().toServer(System.nanoTime()));
		long seconds = (left + 999_999_999L) / 1_000_000_000L;
		return seconds >= 60
				? Component.translatable("absolutecinema.screen.leaving_minutes", (seconds + 59) / 60).getString()
				: Component.translatable("absolutecinema.screen.leaving_seconds", seconds).getString();
	}

	/** A player's face from their skin, with an outline of {@code ring} if not 0, dimmed while they download. */
	private static void face(SubmitNodeCollector output, PoseStack pose, java.util.UUID player, float x, float y,
	                         float size, int ring, boolean dim, int layer) {
		float base = layer * LIFT * 3;
		Minecraft mc = Minecraft.getInstance();
		var info = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(player);
		if (info == null) {
			return;
		}
		Identifier skin = info.getSkin().body().texturePath();
		float half = size / 2F;
		if (ring != 0) {
			float r = size * 0.12F;
			quad(output, pose, white, x - half - r, y - half - r, x + half + r, y + half + r, base + LIFT * 3, ring, false);
		}
		int tint = dim ? 0xFF707070 : 0xFFFFFFFF;
		// the face is 8..16 of the 64 wide skin, the hat layer 40..48 over it
		uvQuad(output, pose, skin, x - half, y - half, x + half, y + half, base + LIFT * 4, 8F / 64, 8F / 64, 16F / 64,
				16F / 64, tint);
		uvQuad(output, pose, skin, x - half * 1.08F, y - half * 1.08F, x + half * 1.08F, y + half * 1.08F, base + LIFT * 5,
				40F / 64, 8F / 64, 48F / 64, 16F / 64, tint);
	}

	private static void uvQuad(SubmitNodeCollector output, PoseStack pose, Identifier texture, float x0, float y0,
	                           float x1, float y1, float z, float u0, float v0, float u1, float v1, int argb) {
		float top = -y0;
		float bottom = -y1;
		output.submitCustomGeometry(pose, seeThrough ? RenderTypes.textSeeThrough(texture) : RenderTypes.text(texture),
				(matrix, consumer) -> {
					vertex(consumer, matrix, x0, bottom, z, u0, v1, argb);
					vertex(consumer, matrix, x1, bottom, z, u1, v1, argb);
					vertex(consumer, matrix, x1, top, z, u1, v0, argb);
					vertex(consumer, matrix, x0, top, z, u0, v0, argb);
				});
	}

	private static String time(long nanos) {
		long total = Math.max(0, nanos / 1_000_000_000L);
		return total >= 3600 ? "%d:%02d:%02d".formatted(total / 3600, total / 60 % 60, total % 60)
				: "%d:%02d".formatted(total / 60, total % 60);
	}

	/**
	 * The picture's surface: flat, or bent around the viewer by {@code curve} degrees edge to edge, drawn as
	 * narrow strips. Half-sizes {@code w}, {@code h}; the middle stays at the center, the edges come forward.
	 */
	/**
	 * The picture and the frame are opaque: drawn with the solid geometry, before anything translucent, so a text
	 * display's background or glass in front of a screen shows the picture behind it, not the world.
	 */
	private static boolean opaque;

	private static net.minecraft.client.renderer.rendertype.RenderType type(Identifier texture) {
		if (seeThrough) {
			return RenderTypes.textSeeThrough(texture);
		}
		return opaque ? RenderTypes.beaconBeam(texture, false) : RenderTypes.text(texture);
	}

	private static void surface(SubmitNodeCollector output, PoseStack pose, Identifier texture, float w, float h,
	                            float curve, float z, int argb, boolean back) {
		opaque = (argb >>> 24) == 0xFF;
		try {
			surfaceOf(output, pose, texture, w, h, curve, z, argb, back);
		} finally {
			opaque = false;
		}
	}

	private static void surfaceOf(SubmitNodeCollector output, PoseStack pose, Identifier texture, float w, float h,
	                              float curve, float z, int argb, boolean back) {
		if (curve < 1F) {
			quad(output, pose, texture, -w, -h, w, h, z, argb, back);
			return;
		}
		double angle = Math.toRadians(curve);
		double radius = 2.0 * w / angle;
		int strips = Math.max(4, (int) Math.ceil(curve / 4F));
		output.submitCustomGeometry(pose, type(texture), (matrix, consumer) -> {
			for (int i = 0; i < strips; i++) {
				double a0 = -angle / 2 + angle * i / strips;
				double a1 = -angle / 2 + angle * (i + 1) / strips;
				float x0 = (float) (radius * Math.sin(a0));
				float x1 = (float) (radius * Math.sin(a1));
				float z0 = z + (float) (radius * (1 - Math.cos(a0)));
				float z1 = z + (float) (radius * (1 - Math.cos(a1)));
				float u0 = (float) i / strips;
				float u1 = (float) (i + 1) / strips;
				if (back) {
					vertex(consumer, matrix, x1, -h, z1, u1, 1, argb);
					vertex(consumer, matrix, x0, -h, z0, u0, 1, argb);
					vertex(consumer, matrix, x0, h, z0, u0, 0, argb);
					vertex(consumer, matrix, x1, h, z1, u1, 0, argb);
				} else {
					vertex(consumer, matrix, x0, -h, z0, u0, 1, argb);
					vertex(consumer, matrix, x1, -h, z1, u1, 1, argb);
					vertex(consumer, matrix, x1, h, z1, u1, 0, argb);
					vertex(consumer, matrix, x0, h, z0, u0, 0, argb);
				}
			}
		});
	}

	// drawing helpers; the screen's plane is local XY, the front looks along +Z, Y up

	private static void quad(SubmitNodeCollector output, PoseStack pose, Identifier texture, float x0, float y0,
	                         float x1, float y1, float z, int argb, boolean back) {
		// y0/y1 are measured downward from the top in the callers' terms: flip to Y up
		float top = -y0;
		float bottom = -y1;
		output.submitCustomGeometry(pose, type(texture), (matrix, consumer) -> {
			if (back) {
				vertex(consumer, matrix, x1, bottom, z, 1, 1, argb);
				vertex(consumer, matrix, x0, bottom, z, 0, 1, argb);
				vertex(consumer, matrix, x0, top, z, 0, 0, argb);
				vertex(consumer, matrix, x1, top, z, 1, 0, argb);
			} else {
				vertex(consumer, matrix, x0, bottom, z, 0, 1, argb);
				vertex(consumer, matrix, x1, bottom, z, 1, 1, argb);
				vertex(consumer, matrix, x1, top, z, 1, 0, argb);
				vertex(consumer, matrix, x0, top, z, 0, 0, argb);
			}
		});
	}

	private static void vertex(VertexConsumer consumer, PoseStack.Pose pose, float x, float y, float z, float u,
	                           float v, int argb) {
		// overlay and normal only count for render types that have them (the opaque picture), others skip them
		consumer.addVertex(pose, x, y, z).setColor(argb).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY)
				.setLight(LIGHT).setNormal(pose, 0F, 0F, 1F);
	}

	/** Centered text, {@code size} blocks high, top at {@code y} (downward). */
	private static void text(SubmitNodeCollector output, PoseStack pose, Font font, Component text, float x, float y,
	                         float size, int color, boolean shadow) {
		FormattedCharSequence line = text.getVisualOrderText();
		float scale = size / font.lineHeight;
		float width = font.width(line);
		pose.pushPose();
		pose.translate(x, -y, LIFT * 3);
		pose.scale(scale, -scale, scale);
		output.submitText(pose, -width / 2F, 0, line, shadow, (seeThrough ? Font.DisplayMode.SEE_THROUGH : Font.DisplayMode.POLYGON_OFFSET), LIGHT, color, 0, 0);
		pose.popPose();
	}

	private static void textLeftAligned(SubmitNodeCollector output, PoseStack pose, Font font, String value, float x,
	                                    float y, float size, int color, float maxWidth) {
		if (value == null || value.isBlank()) {
			return;
		}
		float scale = size / font.lineHeight;
		int maxPixels = (int) (maxWidth / scale);
		String shown = font.plainSubstrByWidth(value, maxPixels);
		if (shown.length() < value.length() && shown.length() > 1) {
			shown = font.plainSubstrByWidth(value, maxPixels - font.width("…")) + "…";
		}
		pose.pushPose();
		pose.translate(x, -y, LIFT * 3);
		pose.scale(scale, -scale, scale);
		output.submitText(pose, 0, 0, Component.literal(shown).getVisualOrderText(), false,
				(seeThrough ? Font.DisplayMode.SEE_THROUGH : Font.DisplayMode.POLYGON_OFFSET), LIGHT, color, 0, 0);
		pose.popPose();
	}

	private static void ensureWhite() {
		if (white != null) {
			return;
		}
		NativeImage image = new NativeImage(1, 1, false);
		image.setPixel(0, 0, 0xFFFFFFFF);
		white = Identifier.fromNamespaceAndPath(AbsoluteCinema.MOD_ID, "white");
		Minecraft.getInstance().getTextureManager().register(white, new DynamicTexture(() -> "white", image));
	}
}
