package ru.deelter.absolutecinema.client.window;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.client.net.ServerLink;
import ru.deelter.absolutecinema.client.screen.ClientScreen;
import ru.deelter.absolutecinema.client.screen.ScreenRegistry;
import ru.deelter.absolutecinema.sync.Protocol;
import ru.deelter.absolutecinema.sync.ScreenInfo;
import ru.deelter.absolutecinema.sync.WindowPose;

/**
 * Moving your own screen the way windows move in a headset. Take it by the bar under it (right click) or look at
 * it and press the grab key: the point you took stays under your crosshair at its distance, the screen always
 * faces you. Mouse wheel pushes it away or pulls it closer, Ctrl + wheel resizes it. Right click or the key again
 * puts it down.
 * <p>
 * Blocks you can walk through, like grass, don't stop it. A wall does: aimed at a wall the screen lies flat on
 * it, pinned like a picture; aimed at the floor it stays above it. Every pose goes to the server five times a
 * second, which passes it on to everyone who sees the screen.
 */
public final class WindowController {

	public static final WindowController INSTANCE = new WindowController();

	private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(
			Identifier.fromNamespaceAndPath(AbsoluteCinema.MOD_ID, "main"));
	private static final double MIN_DISTANCE = 0.8;
	private static final double MAX_DISTANCE = 14;
	private static final float MAX_WIDTH = 8F;
	private static final long SEND_INTERVAL = 200_000_000L;
	/** How fast distance and size follow the wheel: higher is snappier. */
	private static final double EASE_RATE = 14.0;
	/** The speed when let go of is measured over this long. */
	private static final long THROW_WINDOW = 120_000_000L;
	private static final double GLIDE_MIN_SPEED = 1.5;
	private static final double GLIDE_MAX_SPEED = 10.0;
	/** How quickly a glide slows down, per second. */
	private static final double GLIDE_FRICTION = 5.0;
	/** How far a pinned screen stands off the wall. */
	private static final double WALL_GAP = 0.03;

	private KeyMapping grabKey;
	private KeyMapping removeKey;
	private KeyMapping removeKeyAlt;
	private ServerLink link;
	private ClientScreen grabbed;
	/** From the eye to the point taken. */
	private double distance;
	/** From the point taken up to the screen's center, along the screen, in blocks. */
	private double centerAbove;
	/** Where the wheel wants the distance and width; the real ones ease towards them every frame. */
	private double wantedDistance;
	private float wantedWidth;
	private long lastFrameNanos;
	/** The screen's center over the last moments, for the speed it had when let go of. */
	private final java.util.ArrayDeque<Object[]> trail = new java.util.ArrayDeque<>();
	/** A screen let go of while moving glides on and slows down. */
	private ClientScreen gliding;
	private Vec3 glideVelocity = Vec3.ZERO;
	private long glideFrameNanos;
	private boolean pinned;
	/** Taken with a held right click: let go of the button and it is put down, like a pinch. */
	private boolean holdMode;
	private long lastSent;
	private boolean dirty;
	/** A right click was used for a screen: its repeats while the button is held must do nothing. */
	private boolean useHeld;

	private WindowController() {
	}

	public void register(ServerLink link) {
		this.link = link;
		grabKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.absolutecinema.grab",
				InputConstants.KEY_G, CATEGORY));
		removeKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.absolutecinema.remove",
				InputConstants.KEY_DELETE, CATEGORY));
		removeKeyAlt = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.absolutecinema.remove_alt",
				InputConstants.KEY_BACKSPACE, CATEGORY));
	}

	public boolean grabbing() {
		return grabbed != null;
	}

	public boolean holds(ClientScreen screen) {
		return grabbed == screen;
	}

	public boolean pinned() {
		return pinned;
	}

	/**
	 * A right click: @return whether it was a repeat of a click already used, to be swallowed. The game repeats
	 * the use action every few ticks while the button is held, which used to take, put down and open the menu in
	 * one long click.
	 */
	public boolean swallowRepeat() {
		return useHeld;
	}

	public void markUseHandled() {
		useHeld = true;
	}

	/** Client tick: the key, and forgetting a held click once it is let go. */
	public void tick(Minecraft mc) {
		if (useHeld && !mc.options.keyUse.isDown()) {
			useHeld = false;
		}
		if (holdMode && grabbed != null && !mc.options.keyUse.isDown()) {
			release();
		}
		if (grabbed != null && (mc.player == null || mc.gui.screen() != null
				|| ScreenRegistry.INSTANCE.get(grabbed.id()) != grabbed)) {
			release();
		}
		boolean remove = false;
		while (removeKey.consumeClick() | removeKeyAlt.consumeClick()) {
			remove = true;
		}
		if (remove && grabbed != null && link != null) {
			// dropped out of the hand: gone, with the shrink animation once the server confirms
			java.util.UUID id = grabbed.id();
			grabbed = null;
			holdMode = false;
			pinned = false;
			link.send(Protocol.C_CONTROL, out -> {
				ru.deelter.absolutecinema.sync.Wire.writeUuid(out, id);
				out.writeByte(Protocol.ACTION_REMOVE);
				out.writeLong(0);
			});
		}
		while (grabKey.consumeClick()) {
			if (grabbed != null) {
				release();
			} else if (mc.player != null) {
				grabLookedAt(mc);
			}
		}
	}

	private void grabLookedAt(Minecraft mc) {
		Vec3 eye = mc.player.getEyePosition();
		Vec3 look = mc.player.getViewVector(1F);
		for (ClientScreen screen : ScreenRegistry.INSTANCE.screens()) {
			if (!mc.player.getUUID().equals(screen.info.owner())) {
				continue;
			}
			double[] hit = screen.hit(eye, look, MAX_DISTANCE + 2);
			if (hit != null) {
				// v runs down from the top edge: the center is above the point by (v - 0.5) heights
				take(screen, hit[2], (hit[1] - 0.5) * screen.info.height());
				return;
			}
			double handle = screen.hitHandle(eye, look, MAX_DISTANCE + 2);
			if (handle >= 0) {
				take(screen, handle, handleOffset(screen));
				return;
			}
		}
	}

	/** A right click pressed on the handle: carry the screen while the button is held. */
	public void holdBy(ClientScreen screen) {
		toggle(screen);
		holdMode = grabbed != null;
		Minecraft mc = Minecraft.getInstance();
		if (holdMode && mc.player != null) {
			mc.player.sendOverlayMessage(Component.translatable("absolutecinema.window.held"));
		}
	}

	public boolean held() {
		return holdMode;
	}

	/** Takes the screen by its handle, or puts the carried one down. */
	public void toggle(ClientScreen screen) {
		if (grabbed != null || screen == null) {
			release();
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return;
		}
		double at = screen.hitHandle(mc.player.getEyePosition(), mc.player.getViewVector(1F), MAX_DISTANCE + 2);
		take(screen, at >= 0 ? at : Math.sqrt(screen.center().distanceToSqr(mc.player.getEyePosition())),
				handleOffset(screen));
	}

	private static double handleOffset(ClientScreen screen) {
		return screen.info.height() / 2.0 + screen.handleGap() + ClientScreen.HANDLE_HEIGHT / 2.0;
	}

	private void take(ClientScreen screen, double at, double above) {
		if (gliding == screen) {
			gliding = null;
		}
		grabbed = screen;
		distance = Math.clamp(at, MIN_DISTANCE, MAX_DISTANCE);
		wantedDistance = distance;
		wantedWidth = screen.info.width();
		lastFrameNanos = System.nanoTime();
		trail.clear();
		centerAbove = above;
		pinned = false;
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null) {
			mc.player.sendOverlayMessage(Component.translatable("absolutecinema.window.grabbed"));
		}
	}

	private void release() {
		if (grabbed != null) {
			Vec3 velocity = releaseVelocity();
			if (!pinned && velocity.length() > GLIDE_MIN_SPEED) {
				// still moving when let go of: glide on, the pose goes out when it stops
				gliding = grabbed;
				glideVelocity = velocity.length() > GLIDE_MAX_SPEED ? velocity.normalize().scale(GLIDE_MAX_SPEED) : velocity;
				glideFrameNanos = System.nanoTime();
			} else {
				dirty = true;
				send(grabbed, true);
			}
		}
		trail.clear();
		grabbed = null;
		pinned = false;
		holdMode = false;
	}

	/** Every frame, before screens are drawn: the screen follows the view smoothly. */
	public void frame(Minecraft mc) {
		if (mc.player == null || mc.level == null) {
			return;
		}
		if (grabbed == null) {
			glide(mc);
			return;
		}
		long now = System.nanoTime();
		double dt = Math.clamp((now - lastFrameNanos) / 1e9, 0.0, 0.1);
		lastFrameNanos = now;
		// the wheel set where to go; get there smoothly instead of in steps
		double ease = 1.0 - Math.exp(-dt * EASE_RATE);
		distance += (wantedDistance - distance) * ease;
		ScreenInfo sized = grabbed.info;
		if (Math.abs(wantedWidth - sized.width()) > 1e-4) {
			float width = (float) (sized.width() + (wantedWidth - sized.width()) * ease);
			float height = width * sized.height() / sized.width();
			// keep the point taken where it is: the center moves with the new height
			centerAbove *= height / sized.height();
			grabbed.info = sized.withPose(sized.x(), sized.y(), sized.z(), sized.yaw(), sized.pitch(), width, height);
		}
		Vec3 eye = mc.gameRenderer.mainCamera().position();
		float camYaw = mc.gameRenderer.mainCamera().yRot();
		float camPitch = mc.gameRenderer.mainCamera().xRot();
		Vec3 look = Vec3.directionFromRotation(camPitch, camYaw);
		Vec3 point = eye.add(look.scale(distance));
		float yaw = camYaw + 180F;
		float pitch = -camPitch;
		pinned = false;

		// only blocks you collide with stop it: grass, flowers and the like it goes through
		BlockHitResult hit = mc.level.clip(new ClipContext(eye, point.add(look.scale(0.2)),
				ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
		if (hit.getType() == HitResult.Type.BLOCK) {
			Direction face = hit.getDirection();
			Vec3 normal = new Vec3(face.getStepX(), face.getStepY(), face.getStepZ());
			if (face.getAxis().isHorizontal()) {
				// a wall: lie flat on it, like a picture
				point = hit.getLocation().add(normal.scale(WALL_GAP));
				yaw = switch (face) {
					case SOUTH -> 0F;
					case WEST -> 90F;
					case NORTH -> 180F;
					default -> -90F;
				};
				pitch = 0F;
				pinned = true;
			} else {
				// floor or ceiling: stop in front of it
				point = hit.getLocation().subtract(look.scale(0.1)).add(normal.scale(0.05));
			}
		}

		ScreenInfo info = grabbed.info;
		Vec3 up = upOf(yaw, pitch);
		Vec3 center = point.add(up.scale(centerAbove));
		if (!pinned) {
			// keep the whole screen, not only the point taken, out of the ground under it
			double bottom = center.y - info.height() / 2.0 - grabbed.handleGap() - ClientScreen.HANDLE_HEIGHT;
			BlockHitResult ground = mc.level.clip(new ClipContext(new Vec3(center.x, center.y, center.z),
					new Vec3(center.x, bottom, center.z), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
			if (ground.getType() == HitResult.Type.BLOCK && ground.getDirection() == Direction.UP) {
				center = center.add(0, ground.getLocation().y - bottom + 0.02, 0);
			}
			// and its top out of the ceiling over it
			double top = center.y + info.height() / 2.0;
			BlockHitResult ceiling = mc.level.clip(new ClipContext(new Vec3(center.x, center.y, center.z),
					new Vec3(center.x, top, center.z), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
			if (ceiling.getType() == HitResult.Type.BLOCK && ceiling.getDirection() == Direction.DOWN) {
				center = center.add(0, ceiling.getLocation().y - top - 0.02, 0);
			}
		}
		grabbed.info = info.withPose(center.x, center.y, center.z, yaw, pitch, info.width(), info.height());
		trail.addLast(new Object[]{center, now});
		while (trail.size() > 2 && now - (long) trail.peekFirst()[1] > THROW_WINDOW) {
			trail.removeFirst();
		}
		dirty = true;
		send(grabbed, false);
	}

	/** How fast the screen moved over the last moments before it was let go of, blocks per second. */
	private Vec3 releaseVelocity() {
		if (trail.size() < 2) {
			return Vec3.ZERO;
		}
		Object[] first = trail.peekFirst();
		Object[] last = trail.peekLast();
		double seconds = ((long) last[1] - (long) first[1]) / 1e9;
		if (seconds < 0.02) {
			return Vec3.ZERO;
		}
		return ((Vec3) last[0]).subtract((Vec3) first[0]).scale(1.0 / seconds);
	}

	/** A screen let go of while moving: slides on, slows down, stops at blocks and near the player's reach. */
	private void glide(Minecraft mc) {
		if (gliding == null) {
			return;
		}
		if (ScreenRegistry.INSTANCE.get(gliding.id()) != gliding) {
			gliding = null;
			return;
		}
		long now = System.nanoTime();
		double dt = Math.clamp((now - glideFrameNanos) / 1e9, 0.0, 0.1);
		glideFrameNanos = now;
		ScreenInfo info = gliding.info;
		Vec3 from = new Vec3(info.x(), info.y(), info.z());
		Vec3 to = from.add(glideVelocity.scale(dt));
		BlockHitResult hit = mc.level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
				ClipContext.Fluid.NONE, mc.player));
		boolean blocked = hit.getType() == HitResult.Type.BLOCK;
		boolean tooFar = to.distanceTo(mc.player.getEyePosition()) > MAX_DISTANCE;
		if (!blocked && !tooFar) {
			gliding.info = info.withPose(to.x, to.y, to.z, info.yaw(), info.pitch(), info.width(), info.height());
		}
		glideVelocity = glideVelocity.scale(Math.exp(-dt * GLIDE_FRICTION));
		if (blocked || tooFar || glideVelocity.length() < 0.15) {
			dirty = true;
			send(gliding, true);
			gliding = null;
		}
	}

	/** The screen's up direction for a front looking along yaw/pitch, the same way the renderer turns it. */
	private static Vec3 upOf(float yaw, float pitch) {
		double y = Math.toRadians(yaw);
		double p = Math.toRadians(pitch);
		Vec3 front = new Vec3(-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p));
		Vec3 right = new Vec3(Math.cos(y), 0, Math.sin(y));
		return front.cross(right).normalize();
	}

	/** @return whether the wheel was used for the screen */
	public boolean scroll(double amount) {
		if (grabbed == null || amount == 0) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		double factor = Math.pow(1.1, Math.signum(amount));
		if (mc.hasControlDown()) {
			wantedWidth = (float) Math.clamp(wantedWidth * factor, ScreenInfo.MIN_SIZE * 2, MAX_WIDTH);
		} else {
			wantedDistance = Math.clamp(wantedDistance * factor, MIN_DISTANCE, MAX_DISTANCE);
		}
		dirty = true;
		return true;
	}

	private void send(ClientScreen screen, boolean now) {
		long time = System.nanoTime();
		if (!dirty || link == null || screen == null || !now && time - lastSent < SEND_INTERVAL) {
			return;
		}
		lastSent = time;
		dirty = false;
		ScreenInfo info = screen.info;
		WindowPose pose = new WindowPose(info.x(), info.y(), info.z(), info.yaw(), info.pitch(), info.width(),
				info.height(), false);
		link.send(Protocol.C_WINDOW_POSE, pose::write);
	}
}
