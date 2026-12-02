package ru.deelter.absolutecinema.client.screen;

import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import ru.deelter.absolutecinema.client.media.MediaCache;
import ru.deelter.absolutecinema.client.media.MediaPlayer;
import ru.deelter.absolutecinema.sync.MediaInfo;
import ru.deelter.absolutecinema.sync.Phase;
import ru.deelter.absolutecinema.sync.ScreenInfo;
import ru.deelter.absolutecinema.sync.ScreenStatus;
import ru.deelter.absolutecinema.sync.Timeline;

import java.util.List;
import java.util.UUID;

/** A screen as this client knows it. Main thread only. */
public final class ClientScreen {

	/** Another viewer, for the bar with heads. */
	public record Viewer(UUID player, long positionNanos, boolean ready) {
	}

	public ScreenInfo info;
	public int generation;
	public MediaInfo media;
	public Phase phase = Phase.IDLE;
	public Timeline timeline = Timeline.paused(0, 0, 0, false);
	public ScreenStatus status = ScreenStatus.NONE;
	public float statusProgress;
	public List<Viewer> viewers = List.of();
	/** When {@link #viewers} came, to move the heads on between updates. */
	public long viewersAt;
	/** The glow from the sound: its colour (eased from the picture), how bright it is now, and the last frame. */
	public final float[] glowColor = {1F, 0.84F, 0F};
	/** The picture's colour at its left, right, top and bottom, for the dance floor's light on the player's view. */
	/** A flash in the picture (a cut through one bright colour): when, its colour, the last frame's brightness. */
	public long flashAt;
	public final float[] flashColor = new float[3];
	public float lastBrightness;
	public final float[][] sideColors = {{1F, 0.84F, 0F}, {1F, 0.84F, 0F}, {1F, 0.84F, 0F}, {1F, 0.84F, 0F}};
	public float glowLevel;
	/** For the bounce: the loudness's slow average, and the last beat, decaying. */
	public float beat;
	/** Beat detection: the recent peak loudness, the last normalised level, the average rise, the last beat. */
	public float peak = 0.05F;
	public float lastNorm;
	public float riseAverage = 0.01F;
	public long lastBeatAt;
	public long glowFrameAt;
	/** When this client last asked the server to send this screen again. */
	public long resyncAt;
	/** What is queued after the current media, as the server labels it. */
	public List<String> queue = List.of();
	/** The server's revision of {@link #queue}, sent back with edits; and how many are queued in all. */
	public int queueRevision;
	public int queueTotal;
	/** Last frame the heads were drawn, for easing. */
	public long headFrameAt;
	/** The pause sign: 0 gone, 1 fully shown, eased between; and when it was last drawn. */
	public float pauseShown;
	public long pauseFrameAt;
	/** Where each head is drawn now, eased towards where it should be. */
	public final java.util.Map<UUID, Float> headShown = new java.util.HashMap<>();

	MediaCache.Download download;
	/** The sound in another language, when one is wanted and the server has it; null: the sound in {@link #download}. */
	MediaCache.Download audioDownload;
	/** Language of {@link #audioDownload}, null for the original. */
	String audioTrack;
	/** The other language failed to download: the original plays until the media changes. */
	boolean audioTrackFailed;
	MediaPlayer player;
	/** Its sound's share now, eased: below 1 while another screen has your attention. */
	float duck = 1F;
	boolean readySent;
	int ticksToReport;

	public Identifier videoTexture;
	public Identifier coverTexture;
	public boolean coverRequested;
	/** Bumped whenever the cover is let go: a picture arriving for an older request is dropped, not registered. */
	public int coverRequest;
	/** When it appeared and when it started to vanish, for the pop animation; 0 = no animation. */
	public long appearNanos;
	public long vanishNanos;
	/** When the crosshair came onto the handle, 0 while it is elsewhere; and how lit the handle is, 0..1. */
	/** Watching on your own: this timeline, in local time, instead of the server's. Null when in sync. */
	public Timeline solo;
	/** Part of the screen is inside solid blocks: it is then drawn through them, and only then. */
	public boolean inBlocks;
	public long handleHoverNanos;
	public float handleGlow;

	ClientScreen(ScreenInfo info) {
		this.info = info;
	}

	public UUID id() {
		return info.id();
	}

	public Vec3 center() {
		return new Vec3(info.x(), info.y(), info.z());
	}

	public MediaPlayer player() {
		return player;
	}

	public MediaCache.Download download() {
		return download;
	}

	/** Language of the sound in another language that plays, null for the original. */
	public String audioTrack() {
		return audioTrack;
	}

	/** Its sound's share now: below 1 while another screen has your attention. */
	public float duck() {
		return duck;
	}

	/** The download of the sound in another language, or null. */
	public MediaCache.Download audioDownload() {
		return audioDownload;
	}

	/** The way the front looks, a unit vector. */
	public Vec3 front() {
		double yaw = Math.toRadians(info.yaw());
		double pitch = Math.toRadians(info.pitch());
		return new Vec3(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
	}

	/**
	 * Where a ray from {@code from} along {@code direction} meets the screen, as (u, v) in 0..1 from its top left,
	 * or null if it misses or hits the back.
	 */
	public double[] hit(Vec3 from, Vec3 direction, double reach) {
		double[] point = plane(from, direction, reach);
		return point != null && point[0] >= 0 && point[0] <= 1 && point[1] >= 0 && point[1] <= 1 ? point : null;
	}

	/** Whether a corner or the middle of the screen is inside a block you would collide with. */
	public boolean insideBlocks(net.minecraft.world.level.Level level) {
		double yaw = Math.toRadians(info.yaw());
		Vec3 normal = front();
		Vec3 right = new Vec3(Math.cos(yaw), 0, Math.sin(yaw));
		Vec3 up = normal.cross(right).normalize();
		Vec3 c = center();
		double hw = info.width() / 2.0 * 0.95;
		double hh = info.height() / 2.0 * 0.95;
		for (int sx = -1; sx <= 1; sx++) {
			for (int sy = -1; sy <= 1; sy++) {
				Vec3 p = c.add(right.scale(sx * hw)).add(up.scale(sy * hh));
				net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.containing(p);
				if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()) {
					return true;
				}
			}
		}
		return false;
	}

	/** Size of the grab handle under a player's own screen, in blocks, the way it is drawn. */
	/** Head size on the bar under the screen, in blocks: grows with the screen, within reason. */
	public float barHead() {
		return Math.clamp(info.height() * 0.055F, 0.05F, 0.2F);
	}

	/** Room the bar with time and heads takes under the screen. */
	public float barSpace() {
		return 0.05F + barHead() * 1.1F + Math.clamp(info.height() * 0.045F, 0.05F, 0.2F) * 1.2F;
	}

	/** The grab handle sits under the bar. */
	public float handleGap() {
		return barSpace() + 0.06F;
	}
	public static final float HANDLE_HEIGHT = 0.07F;

	/** Width of the handle: a third of the screen, but always easy to aim at. */
	public float handleWidth() {
		return Math.clamp(info.width() * 0.3F, 0.35F, 2.5F);
	}

	/** @return distance to the handle under the screen if the ray hits it, else -1 */
	public double hitHandle(Vec3 from, Vec3 direction, double reach) {
		double[] point = plane(from, direction, reach);
		if (point == null) {
			return -1;
		}
		// back to blocks from the screen's middle; a little extra all around, it is small
		double x = (point[0] - 0.5) * info.width();
		double below = (point[1] - 1.0) * info.height();
		double slack = 0.05;
		boolean inside = Math.abs(x) <= handleWidth() / 2 + slack
				&& below >= handleGap() - slack && below <= handleGap() + HANDLE_HEIGHT + slack;
		return inside ? point[2] : -1;
	}

	/** Where the ray meets the screen's plane, as (u, v, distance), u and v not limited to the screen. */
	private double[] plane(Vec3 from, Vec3 direction, double reach) {
		Vec3 normal = front();
		double facing = direction.dot(normal);
		if (facing >= -1e-4) {
			return null;
		}
		double t = center().subtract(from).dot(normal) / facing;
		if (t < 0 || t > reach) {
			return null;
		}
		Vec3 point = from.add(direction.scale(t)).subtract(center());
		double yaw = Math.toRadians(info.yaw());
		Vec3 right = new Vec3(Math.cos(yaw), 0, Math.sin(yaw));
		Vec3 up = normal.cross(right).normalize();
		double u = point.dot(right) / info.width() + 0.5;
		double v = 0.5 - point.dot(up) / info.height();
		return new double[]{u, v, t};
	}
}
