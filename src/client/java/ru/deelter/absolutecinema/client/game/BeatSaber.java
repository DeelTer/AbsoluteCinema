package ru.deelter.absolutecinema.client.game;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * An easter egg, all on this client: {@code /cinemaclient beatsaber}. On the beats of the screen you hear, blocks
 * fly at you from far ahead (wherever you look when they start); hit the red ones as they reach you. In calm
 * moments an oak bar comes at head height (sneak under it) or at your feet (jump over it). Nothing is spawned in
 * the world: the blocks are drawn by the mod, the server knows nothing of it.
 */
public final class BeatSaber {

	private enum Kind { HIT, DUCK, JUMP }

	private static final class Note {
		final Kind kind;
		final Vec3 from;
		final Vec3 to;
		final float yaw;
		final long hitTime;
		/** Chosen so it reaches you on a beat. */
		final long flight;
		boolean done;
		boolean hinted;

		Note(Kind kind, Vec3 from, Vec3 to, float yaw, long hitTime, long flight) {
			this.kind = kind;
			this.from = from;
			this.to = to;
			this.yaw = yaw;
			this.hitTime = hitTime;
			this.flight = flight;
		}

		double progress(long now) {
			return 1.0 + (now - hitTime) / (double) flight;
		}

		Vec3 position(long now) {
			return from.lerp(to, progress(now));
		}
	}

	/** Far enough to see them come, slow enough to read them. */
	private static final double SPAWN_DISTANCE = 13;
	/** Timing in media nanoseconds. */
	/**
	 * How long a block is in view before its beat. Constant speed (about 8 blocks a second over 13 blocks):
	 * rhythm games keep the approach steady because the eye reads the rhythm from even motion; speeding up or
	 * slowing down is a difficulty modifier there, not the default.
	 */
	private static final long FLIGHT_NANOS = 1_600_000_000L;
	/** The block's arrival: it pops into its lane, growing and spinning in, before the steady approach. */
	private static final long JUMP_IN_NANOS = 250_000_000L;
	private static final long MIN_FLIGHT = 350_000_000L;
	public static final int MAX_NOTES = 10;

	/**
	 * How hard it plays. Chill: fewer blocks, still on the beat, slower, no aiming. Normal: a block per beat, the
	 * one you look at is the one you hit. Hard: denser, faster, lanes wider and at three heights, aim closer.
	 */
	public enum Mode {
		CHILL(450_000_000L, 4, 2_000_000_000L, 0.6, 0.0, 7_000_000_000L, -1.0),
		NORMAL(240_000_000L, 7, 1_600_000_000L, 0.65, 0.0, 4_000_000_000L, 0.75),
		HARD(170_000_000L, 10, 1_300_000_000L, 0.85, 0.4, 3_000_000_000L, 0.85);

		final long gap;
		final int maxNotes;
		final long flight;
		final double laneSpread;
		final double heightSpread;
		final long obstacleGap;
		/** Cosine of the widest angle between your view and a block you can hit; -1 for anywhere. */
		final double aim;

		Mode(long gap, int maxNotes, long flight, double laneSpread, double heightSpread, long obstacleGap,
		     double aim) {
			this.gap = gap;
			this.maxNotes = maxNotes;
			this.flight = flight;
			this.laneSpread = laneSpread;
			this.heightSpread = heightSpread;
			this.obstacleGap = obstacleGap;
			this.aim = aim;
		}
	}

	private static Mode mode = Mode.NORMAL;
	private static final long MIN_GAP = 240_000_000L;
	/** A hit counts this early before its beat... */
	private static final long HIT_WINDOW = 100_000_000L;
	/** ...and this late after it: people react to what they see a little late, rhythm games allow for it. */
	private static final long LATE_WINDOW = 160_000_000L;
	/** The outline starts to show this long before the beat. */
	private static final long CUE_NANOS = 450_000_000L;
	private static final long OBSTACLE_GAP = 4_000_000_000L;

	private static final Identifier RED = Identifier.withDefaultNamespace("textures/block/red_concrete.png");
	private static final Identifier OAK = Identifier.withDefaultNamespace("textures/block/oak_planks.png");

	private static boolean on;
	private static final List<Note> notes = new ArrayList<>();
	/** The lane's direction: kept while you turn to hit, changed only when you face elsewhere for a while. */
	private static float laneYaw = Float.NaN;
	private static long facingAwaySince;
	private static long lastScheduledBeat;
	private static int lastLane = -1;

	private static long lastObstacle;
	/** The first beat given a block since starting: bars come only after a warm-up. */
	private static long firstBeat = Long.MIN_VALUE;
	private static final long WARM_UP = 8_000_000_000L;
	private static int score;
	private static int combo;
	private static int best;
	private static int missed;
	private static float heardCalm = 1F;
	private static long feedbackAt;
	private static boolean feedbackGood;

	private BeatSaber() {
	}

	/** Blocks in the air and the score, for tests. */
	public static Mode mode() {
		return mode;
	}

	public static String state() {
		return notes.size() + " in the air, score " + score + ", combo " + combo + ", missed " + missed;
	}

	public static boolean on() {
		return on;
	}

	/** @return whether it is on now */
	public static boolean toggle() {
		return play(on ? null : mode);
	}

	/** Starts in this mode, or stops with null; picking the mode it already plays stops it too. */
	public static boolean play(Mode chosen) {
		on = chosen != null && !(on && chosen == mode);
		if (chosen != null) {
			mode = chosen;
		}
		resetNotes(null, null);
		laneYaw = Float.NaN;
		score = 0;
		combo = 0;
		missed = 0;
		return on;
	}

	/** The nearest screen you hear this frame: its player knows the beats to come. */
	private static ru.deelter.absolutecinema.client.media.MediaPlayer heardPlayer;
	private static double heardDistance = Double.MAX_VALUE;
	private static ru.deelter.absolutecinema.client.media.MediaPlayer activePlayer;
	private static Object activeAudio;

	private static void resetNotes(ru.deelter.absolutecinema.client.media.MediaPlayer player, Object audio) {
		activePlayer = player;
		activeAudio = audio;
		notes.clear();
		lastScheduledBeat = Long.MIN_VALUE / 2;
		lastObstacle = Long.MIN_VALUE / 2;
		firstBeat = Long.MIN_VALUE;
		lastLane = -1;
	}

	public static void offerPlayer(ru.deelter.absolutecinema.client.media.MediaPlayer player, double distance,
	                               float level) {
		if (player != null && player.rhythmSource() != null && distance < heardDistance) {
			heardPlayer = player;
			heardDistance = distance;
			heardCalm = level;
		}
	}

	/** Left click while playing: a swing at the nearest red block in reach. */
	public static void swing() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return;
		}
		swingArm(mc);
		if (activePlayer == null || activeAudio != activePlayer.rhythmSource() || activePlayer.rhythmPaused()) {
			return;
		}
		long now = activePlayer.position();
		Note best = null;
		long bestError = Long.MAX_VALUE;
		for (Note note : notes) {
			long offset = now - note.hitTime;
			boolean inWindow = offset >= -HIT_WINDOW && offset <= LATE_WINDOW;
			long error = Math.abs(offset);
			if (!note.done && note.kind == Kind.HIT && inWindow && error < bestError && aimedAt(mc, note, now)) {
				best = note;
				bestError = error;
			}
		}
		if (best == null) {
			return;
		}
		long offset = now - best.hitTime;
		judgement = Math.abs(offset) <= 35_000_000L ? "perfect" : Math.abs(offset) <= 80_000_000L ? "good"
				: offset < 0 ? "early" : "late";
		best.done = true;
		combo++;
		BeatSaber.best = Math.max(BeatSaber.best, combo);
		// Earlier and later cuts earn the same points for the same timing error.
		int points = (int) Math.round(100 * (1 + Math.min(combo, 16) / 8.0) * (1.4 - Math.min(1.0, bestError / (double) LATE_WINDOW) * 0.6));
		score += points;
		Vec3 at = best.position(now);
		for (int i = 0; i < 14; i++) {
			ThreadLocalRandom random = ThreadLocalRandom.current();
			mc.level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.CONCRETE.red().defaultBlockState()),
					at.x, at.y, at.z, random.nextGaussian() * 0.15, random.nextGaussian() * 0.15 + 0.1,
					random.nextGaussian() * 0.15);
		}
		mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BASEDRUM.value(),
				1F + Math.min(combo, 10) * 0.03F));
		feedback(true);
	}

	/** The arm's swing: one argument in 26.2, three in 26.3; whichever this game has. */
	private static java.lang.reflect.Method swingMethod;
	private static boolean swingLooked;

	private static void swingArm(Minecraft mc) {
		if (swingLooked) {
			if (swingMethod != null) {
				try {
					swingMethod.invoke(mc.player, InteractionHand.MAIN_HAND);
				} catch (ReflectiveOperationException | RuntimeException ignored) {
					// no animation then
				}
			}
			return;
		}
		swingLooked = true;
		for (java.lang.reflect.Method method : net.minecraft.world.entity.LivingEntity.class.getMethods()) {
			if (!method.getName().equals("swing") || method.getParameterCount() == 0
					|| method.getParameterTypes()[0] != InteractionHand.class) {
				continue;
			}
			try {
				if (method.getParameterCount() == 1) {
					swingMethod = method;
					method.invoke(mc.player, InteractionHand.MAIN_HAND);
					return;
				}
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				// no animation then
			}
		}
	}

	/** In normal and hard you hit the block you look at: within the mode's angle of your view. */
	private static boolean aimedAt(Minecraft mc, Note note, long now) {
		if (mode.aim <= -1.0) {
			return true;
		}
		Vec3 eye = mc.player.getEyePosition();
		Vec3 to = note.position(now).subtract(eye);
		double length = to.length();
		return length < 0.01 || to.scale(1 / length).dot(mc.player.getViewVector(1F)) >= mode.aim;
	}

	/** What the last block earned, shown under the score for a moment. */
	private static String judgement = "";

	private static void feedback(boolean good) {
		feedbackAt = System.nanoTime();
		feedbackGood = good;
	}

	private static void fail() {
		judgement = "miss";
		combo = 0;
		missed++;
		Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BASS.value(),
				0.6F));
		feedback(false);
	}

	/** Each frame, with the screens: spawn on new beats, judge what reached you, draw the rest. */
	public static void render(SubmitNodeCollector output, Vec3 camera, PoseStack pose) {
		Minecraft mc = Minecraft.getInstance();
		var player = heardPlayer;
		float calm = heardCalm;
		heardPlayer = null;
		heardDistance = Double.MAX_VALUE;
		heardCalm = 1F;
		if (!on || mc.player == null || mc.level == null) {
			return;
		}
		Object source = player == null ? null : player.rhythmSource();
		if (activePlayer != player || activeAudio != source) {
			resetNotes(player, source);
		}
		if (source == null) {
			return;
		}

		long now = player.position();
		if (!player.rhythmPaused()) {
			judge(mc, now);
			long wallTime = System.nanoTime();
			for (long beat : player.beatsAhead()) {
				long lead = beat - now;
				if (lead > mode.flight || notes.size() >= mode.maxNotes) {
					break;
				}
				if (lead >= MIN_FLIGHT && beat - lastScheduledBeat >= mode.gap) {
					spawn(mc, wallTime, beat, calm);
					lastScheduledBeat = beat;
				}
			}
			hint(mc, now);
		}
		for (Note note : notes) {
			if (!note.done) {
				draw(output, pose, camera, note, Math.min(now, note.hitTime + LATE_WINDOW));
			}
		}
	}

	/** The lane follows your view only once you have faced elsewhere for three seconds. */
	private static float laneYaw(Minecraft mc, long now) {
		float yaw = mc.player.getYRot();
		if (Float.isNaN(laneYaw)) {
			laneYaw = yaw;
		}
		float off = Math.abs(net.minecraft.util.Mth.wrapDegrees(yaw - laneYaw));
		if (off < 100F) {
			facingAwaySince = 0;
		} else if (facingAwaySince == 0) {
			facingAwaySince = now;
		} else if (now - facingAwaySince > 3_000_000_000L) {
			laneYaw = yaw;
			facingAwaySince = 0;
		}
		return laneYaw;
	}

	private static void spawn(Minecraft mc, long wallTime, long beat, float calm) {
		float yaw = laneYaw(mc, wallTime);
		ThreadLocalRandom random = ThreadLocalRandom.current();
		Vec3 forward = Vec3.directionFromRotation(0F, yaw);
		Vec3 right = new Vec3(-forward.z, 0, forward.x);
		Vec3 eye = mc.player.getEyePosition();
		Vec3 feet = mc.player.position();
		Kind kind = Kind.HIT;
		// obstacles only in calmer moments, and not too often
		if (firstBeat == Long.MIN_VALUE) {
			firstBeat = beat;
		}
		if (beat - firstBeat > WARM_UP && calm < 0.4F && beat - lastObstacle > mode.obstacleGap
				&& random.nextFloat() < 0.6F) {
			kind = random.nextBoolean() ? Kind.DUCK : Kind.JUMP;
			lastObstacle = beat;
		}
		int lane = random.nextInt(lastLane < 0 ? 3 : 2);
		if (lastLane >= 0 && lane >= lastLane) {
			lane++;
		}
		if (kind == Kind.HIT) {
			lastLane = lane;
		}
		Vec3 target = switch (kind) {
			case HIT -> eye.add(forward.scale(2.8)).add(right.scale((lane - 1) * mode.laneSpread))
					.add(0, -0.35 + (mode.heightSpread > 0 ? (random.nextInt(3) - 1) * mode.heightSpread : 0), 0);
			case DUCK -> eye.add(0, -0.05, 0);
			case JUMP -> feet.add(0, 0.2, 0);
		};
		Vec3 from = target.add(forward.scale(SPAWN_DISTANCE));
		// the player's own latency correction: headphones and sound cards differ
		long offset = ru.deelter.absolutecinema.client.config.ClientConfig.get().beatSaberOffsetMs * 1_000_000L;
		notes.add(new Note(kind, from, target, yaw, beat + offset, mode.flight));
	}

	private static void judge(Minecraft mc, long now) {
		for (Iterator<Note> it = notes.iterator(); it.hasNext(); ) {
			Note note = it.next();
			double progress = note.progress(now);
			if (!note.done && now >= note.hitTime + (note.kind == Kind.HIT ? LATE_WINDOW + 1 : 0)) {
				note.done = true;
				switch (note.kind) {
					case HIT -> fail();
					case DUCK -> {
						if (mc.player.isCrouching()) {
							pass();
						} else {
							fail();
						}
					}
					case JUMP -> {
						if (!mc.player.onGround()) {
							pass();
						} else {
							fail();
						}
					}
				}
			}
			// a hit block is gone at once; the others fly on past you a little
			if (note.done && (note.kind == Kind.HIT || progress > 1.25)) {
				it.remove();
			}
		}
	}

	/** "Sneak!" or "Jump!" over the hotbar when a bar is about a second away, once per bar. */
	private static void hint(Minecraft mc, long now) {
		for (Note note : notes) {
			if (note.kind == Kind.HIT || note.hinted || note.done || note.progress(now) < 0.45) {
				continue;
			}
			note.hinted = true;
			mc.gui.hud.setOverlayMessage(Component.translatable(note.kind == Kind.DUCK
					? "absolutecinema.beatsaber.duck" : "absolutecinema.beatsaber.jump"), true);
		}
	}

	private static void pass() {
		combo++;
		best = Math.max(best, combo);
		score += 50;
		feedback(true);
	}

	private static void draw(SubmitNodeCollector output, PoseStack pose, Vec3 camera, Note note, long now) {
		Vec3 at = note.position(now);
		pose.pushPose();
		pose.translate(at.x - camera.x, at.y - camera.y, at.z - camera.z);
		pose.mulPose(new Matrix4f().rotationY((float) Math.toRadians(-note.yaw)));
		// jump in: grow from a point with a little overshoot, spinning faster at first
		float in = (float) Math.clamp(note.progress(now) * note.flight / JUMP_IN_NANOS, 0.0, 1.0);
		float c = 1.70158F;
		float grow = in >= 1F ? 1F : 1F + (c + 1F) * (float) Math.pow(in - 1F, 3) + c * (float) Math.pow(in - 1F, 2);
		float settle = (1F - in) * (1F - in);
		pose.scale(grow, grow, grow);
		if (note.kind == Kind.HIT) {
			// a steady spin as it comes, so it reads as a thing flying, not a sticker
			pose.mulPose(new Matrix4f().rotationZ((float) (note.progress(now) * Math.PI + settle * Math.PI * 2)));
			box(output, pose, RED, 0.25F, 0.25F, 0.25F);
			cue(output, pose, note, now);
		} else {
			box(output, pose, OAK, 1.6F, 0.12F, 0.25F);
		}
		pose.popPose();
	}

	/**
	 * The timing cue: a glowing shell around the block that fades in over the last moments before its beat,
	 * brightest yellow exactly on it, turning red as it gets late.
	 */
	private static void cue(SubmitNodeCollector output, PoseStack pose, Note note, long now) {
		long offset = now - note.hitTime;
		if (offset < -CUE_NANOS) {
			return;
		}
		int argb;
		if (offset <= 0) {
			float in = 1F - (float) -offset / CUE_NANOS;
			argb = Math.round(in * in * 220F) << 24 | 0xFFD700;
		} else {
			float late = Math.min(1F, (float) offset / LATE_WINDOW);
			int green = Math.round(0xD7 * (1F - late));
			argb = 220 << 24 | 0xFF0000 | green << 8;
		}
		float h = 0.33F;
		output.submitCustomGeometry(pose, RenderTypes.lightning(), (matrix, consumer) -> {
			shell(consumer, matrix, h, argb);
		});
	}

	/** A box of half-size {@code h} in one colour, faces both ways, for an additive glow. */
	private static void shell(VertexConsumer consumer, PoseStack.Pose matrix, float h, int argb) {
		float[][] faces = {
				{-h, -h, h, h, -h, h, h, h, h, -h, h, h}, {h, -h, -h, -h, -h, -h, -h, h, -h, h, h, -h},
				{-h, -h, -h, -h, -h, h, -h, h, h, -h, h, -h}, {h, -h, h, h, -h, -h, h, h, -h, h, h, h},
				{-h, h, h, h, h, h, h, h, -h, -h, h, -h}, {-h, -h, -h, h, -h, -h, h, -h, h, -h, -h, h}};
		for (float[] f : faces) {
			for (int i = 0; i < 4; i++) {
				consumer.addVertex(matrix, f[i * 3], f[i * 3 + 1], f[i * 3 + 2]).setColor(argb);
			}
			for (int i = 3; i >= 0; i--) {
				consumer.addVertex(matrix, f[i * 3], f[i * 3 + 1], f[i * 3 + 2]).setColor(argb);
			}
		}
	}

	/** A textured box of half-sizes {@code hx, hy, hz} around the origin. */
	private static void box(SubmitNodeCollector output, PoseStack pose, Identifier texture, float hx, float hy,
	                        float hz) {
		// seen through walls: a block coming from behind one must still be readable in time
		output.submitCustomGeometry(pose, RenderTypes.textSeeThrough(texture), (matrix, consumer) -> {
			face(consumer, matrix, -hx, -hy, hz, hx, -hy, hz, hx, hy, hz, -hx, hy, hz);
			face(consumer, matrix, hx, -hy, -hz, -hx, -hy, -hz, -hx, hy, -hz, hx, hy, -hz);
			face(consumer, matrix, -hx, -hy, -hz, -hx, -hy, hz, -hx, hy, hz, -hx, hy, -hz);
			face(consumer, matrix, hx, -hy, hz, hx, -hy, -hz, hx, hy, -hz, hx, hy, hz);
			face(consumer, matrix, -hx, hy, hz, hx, hy, hz, hx, hy, -hz, -hx, hy, -hz);
			face(consumer, matrix, -hx, -hy, -hz, hx, -hy, -hz, hx, -hy, hz, -hx, -hy, hz);
		});
	}

	private static void face(VertexConsumer consumer, PoseStack.Pose matrix, float x0, float y0, float z0, float x1,
	                         float y1, float z1, float x2, float y2, float z2, float x3, float y3, float z3) {
		vertex(consumer, matrix, x0, y0, z0, 0, 1);
		vertex(consumer, matrix, x1, y1, z1, 1, 1);
		vertex(consumer, matrix, x2, y2, z2, 1, 0);
		vertex(consumer, matrix, x3, y3, z3, 0, 0);
	}

	private static void vertex(VertexConsumer consumer, PoseStack.Pose matrix, float x, float y, float z, float u,
	                           float v) {
		consumer.addVertex(matrix, x, y, z).setColor(0xFFFFFFFF).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY)
				.setLight(LightCoordsUtil.FULL_BRIGHT).setNormal(matrix, 0F, 1F, 0F);
	}

	/** Score and combo at the top of the view; red or green for a moment after each block. */
	public static void hud(GuiGraphicsExtractor graphics) {
		if (!on) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		int x = graphics.guiWidth() / 2;
		long since = System.nanoTime() - feedbackAt;
		int color = since < 300_000_000L ? (feedbackGood ? 0xFF55FF55 : 0xFFFF5555) : 0xFFFFD700;
		graphics.centeredText(mc.font, Component.translatable("absolutecinema.beatsaber.score", score), x, 8, color);
		graphics.centeredText(mc.font, Component.translatable("absolutecinema.beatsaber.combo", combo, best, missed),
				x, 20, 0xFFC7B9A6);
		if (since < 500_000_000L && !judgement.isEmpty()) {
			int tone = switch (judgement) {
				case "perfect" -> 0xFFFFD700;
				case "good" -> 0xFF55FF55;
				case "miss" -> 0xFFFF5555;
				default -> 0xFFFFAA55;
			};
			graphics.centeredText(mc.font, Component.translatable("absolutecinema.beatsaber." + judgement), x, 34, tone);
		}
	}
}
