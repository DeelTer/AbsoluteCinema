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
		final long born;
		/** Chosen so it reaches you on a beat. */
		final long flight;
		boolean done;
		boolean hinted;

		Note(Kind kind, Vec3 from, Vec3 to, float yaw, long born, long flight) {
			this.kind = kind;
			this.from = from;
			this.to = to;
			this.yaw = yaw;
			this.born = born;
			this.flight = flight;
		}

		double progress(long now) {
			return (now - born) / (double) flight;
		}

		Vec3 position(long now) {
			return from.lerp(to, progress(now));
		}
	}

	/** Far enough to see them come, slow enough to read them. */
	private static final double SPAWN_DISTANCE = 16;
	private static final long FLIGHT_NANOS = 2_000_000_000L;
	/** No more than this many in the air, and at least this long between two: a game, not a flood. */
	private static final int MAX_NOTES = 6;
	private static final long MIN_GAP = 300_000_000L;
	private static final long OBSTACLE_GAP = 4_000_000_000L;
	/** A red block can be hit while this close (blocks along its path). */
	private static final double HIT_FROM = 3.4;
	private static final double HIT_TO = 0.6;

	private static final Identifier RED = Identifier.withDefaultNamespace("textures/block/red_concrete.png");
	private static final Identifier OAK = Identifier.withDefaultNamespace("textures/block/oak_planks.png");

	private static boolean on;
	private static final List<Note> notes = new ArrayList<>();
	private static long lastBeatSeen;
	/** Recent beats, to tell the tempo and land each block on a coming beat. */
	private static final java.util.ArrayDeque<Long> beats = new java.util.ArrayDeque<>();
	/** The lane's direction: kept while you turn to hit, changed only when you face elsewhere for a while. */
	private static float laneYaw = Float.NaN;
	private static long facingAwaySince;
	private static long lastSpawn;

	private static long lastObstacle;
	private static int score;
	private static int combo;
	private static int best;
	private static int missed;
	/** The beat of a screen heard this frame, for the next spawn. */
	private static float heardBeat;
	private static long heardBeatAt;
	private static float heardCalm = 1F;
	private static long feedbackAt;
	private static boolean feedbackGood;

	private BeatSaber() {
	}

	/** Blocks in the air and the score, for tests. */
	public static String state() {
		return notes.size() + " in the air, score " + score + ", combo " + combo + ", missed " + missed;
	}

	public static boolean on() {
		return on;
	}

	/** @return whether it is on now */
	public static boolean toggle() {
		on = !on;
		notes.clear();
		beats.clear();
		laneYaw = Float.NaN;
		score = 0;
		combo = 0;
		missed = 0;
		return on;
	}

	/** A screen you hear had this beat: the strongest of the frame starts the next block. */
	public static void offerBeat(float beat, long beatAt, float level) {
		if (beatAt > heardBeatAt || beat > heardBeat) {
			heardBeat = beat;
			heardBeatAt = Math.max(heardBeatAt, beatAt);
		}
		heardCalm = Math.min(heardCalm, level);
	}

	/** Left click while playing: a swing at the nearest red block in reach. */
	public static void swing() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return;
		}
		swingArm(mc);
		long now = System.nanoTime();
		Note best = null;
		double bestLeft = Double.MAX_VALUE;
		for (Note note : notes) {
			double left = (1 - note.progress(now)) * SPAWN_DISTANCE;
			if (!note.done && note.kind == Kind.HIT && left <= HIT_FROM && left >= HIT_TO - 0.4 && left < bestLeft) {
				best = note;
				bestLeft = left;
			}
		}
		if (best == null) {
			return;
		}
		best.done = true;
		combo++;
		BeatSaber.best = Math.max(BeatSaber.best, combo);
		// closer to you when hit, a cleaner cut: more points
		int points = (int) Math.round(100 * (1 + Math.min(combo, 16) / 8.0) * (1.4 - bestLeft / HIT_FROM * 0.6));
		score += points;
		Vec3 at = best.position(now);
		for (int i = 0; i < 14; i++) {
			ThreadLocalRandom random = ThreadLocalRandom.current();
			mc.level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.CONCRETE.red().defaultBlockState()),
					at.x, at.y, at.z, random.nextGaussian() * 0.15, random.nextGaussian() * 0.15 + 0.1,
					random.nextGaussian() * 0.15);
		}
		mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.EXPERIENCE_ORB_PICKUP,
				1.4F + Math.min(combo, 10) * 0.05F));
		feedback(true);
	}

	/** The arm's swing: one argument in 26.2, three in 26.3; whichever this game has. */
	private static void swingArm(Minecraft mc) {
		for (java.lang.reflect.Method method : net.minecraft.world.entity.LivingEntity.class.getMethods()) {
			if (!method.getName().equals("swing") || method.getParameterCount() == 0
					|| method.getParameterTypes()[0] != InteractionHand.class) {
				continue;
			}
			try {
				if (method.getParameterCount() == 1) {
					method.invoke(mc.player, InteractionHand.MAIN_HAND);
					return;
				}
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				// no animation then
			}
		}
	}

	private static void feedback(boolean good) {
		feedbackAt = System.nanoTime();
		feedbackGood = good;
	}

	private static void fail() {
		combo = 0;
		missed++;
		Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BASS.value(),
				0.6F));
		feedback(false);
	}

	/** Each frame, with the screens: spawn on new beats, judge what reached you, draw the rest. */
	public static void render(SubmitNodeCollector output, Vec3 camera, PoseStack pose) {
		Minecraft mc = Minecraft.getInstance();
		float beat = heardBeat;
		long beatAt = heardBeatAt;
		float calm = heardCalm;
		heardBeat = 0F;
		heardCalm = 1F;
		if (!on || mc.player == null || mc.level == null) {
			return;
		}
		long now = System.nanoTime();
		if (beatAt != lastBeatSeen && beat > 0.4F) {
			lastBeatSeen = beatAt;
			beats.addLast(beatAt);
			while (beats.size() > 9) {
				beats.removeFirst();
			}
			spawn(mc, now, beatAt, calm);
		}
		judge(mc, now);
		hint(mc, now);
		for (Note note : notes) {
			draw(output, pose, camera, note, now);
		}
	}

	/** The beat period: the median gap of the recent beats, or none yet. */
	private static long period() {
		if (beats.size() < 4) {
			return 0;
		}
		List<Long> gaps = new ArrayList<>();
		Long previous = null;
		for (long beat : beats) {
			if (previous != null) {
				gaps.add(beat - previous);
			}
			previous = beat;
		}
		gaps.sort(null);
		long median = gaps.get(gaps.size() / 2);
		// a beat every 0.25 to 1.2 s; outside that it's not a tempo to trust
		return median >= 250_000_000L && median <= 1_200_000_000L ? median : 0;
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

	private static void spawn(Minecraft mc, long now, long beatAt, float calm) {
		float yaw = laneYaw(mc, now);
		if (notes.size() >= MAX_NOTES || now - lastSpawn < MIN_GAP) {
			return;
		}
		lastSpawn = now;
		// land on a coming beat: the first one about two seconds from this beat, at the track's tempo
		long period = period();
		long flight = FLIGHT_NANOS;
		if (period > 0) {
			long beatsAhead = Math.max(1, Math.round((double) FLIGHT_NANOS / period));
			flight = beatAt + beatsAhead * period - now;
			if (flight < 1_200_000_000L) {
				flight += period;
			}
		}
		ThreadLocalRandom random = ThreadLocalRandom.current();
		Vec3 forward = Vec3.directionFromRotation(0F, yaw);
		Vec3 right = new Vec3(-forward.z, 0, forward.x);
		Vec3 eye = mc.player.getEyePosition();
		Vec3 feet = mc.player.position();
		Kind kind = Kind.HIT;
		// obstacles only in calmer moments, and not too often
		if (calm < 0.4F && now - lastObstacle > OBSTACLE_GAP && random.nextFloat() < 0.6F) {
			kind = random.nextBoolean() ? Kind.DUCK : Kind.JUMP;
			lastObstacle = now;
		}
		Vec3 target = switch (kind) {
			case HIT -> eye.add(right.scale((random.nextInt(3) - 1) * 0.7)).add(0, -0.35, 0);
			case DUCK -> eye.add(0, -0.05, 0);
			case JUMP -> feet.add(0, 0.2, 0);
		};
		Vec3 from = target.add(forward.scale(SPAWN_DISTANCE));
		notes.add(new Note(kind, from, target, yaw, now, flight));
	}

	private static void judge(Minecraft mc, long now) {
		for (Iterator<Note> it = notes.iterator(); it.hasNext(); ) {
			Note note = it.next();
			double progress = note.progress(now);
			if (!note.done && progress >= 1.0) {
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
			if (note.done && (note.kind == Kind.HIT && progress < 1.0 || progress > 1.25)) {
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
		// a little spin on the red ones as they come
		if (note.kind == Kind.HIT) {
			pose.mulPose(new Matrix4f().rotationZ((float) (note.progress(now) * Math.PI)));
			box(output, pose, RED, 0.25F, 0.25F, 0.25F);
		} else {
			box(output, pose, OAK, 1.6F, 0.12F, 0.25F);
		}
		pose.popPose();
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
	}
}
