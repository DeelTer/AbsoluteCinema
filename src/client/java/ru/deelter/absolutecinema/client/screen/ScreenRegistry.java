package ru.deelter.absolutecinema.client.screen;

import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import ru.deelter.absolutecinema.client.config.ClientConfig;
import ru.deelter.absolutecinema.client.media.MediaCache;
import ru.deelter.absolutecinema.client.media.MediaPlayer;
import ru.deelter.absolutecinema.client.net.ServerLink;
import ru.deelter.absolutecinema.client.render.ScreenTextures;
import ru.deelter.absolutecinema.sync.MediaInfo;
import ru.deelter.absolutecinema.sync.Phase;
import ru.deelter.absolutecinema.sync.Protocol;
import ru.deelter.absolutecinema.sync.ScreenInfo;
import ru.deelter.absolutecinema.sync.ScreenStatus;
import ru.deelter.absolutecinema.sync.Timeline;
import ru.deelter.absolutecinema.sync.Wire;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Every screen this client was told about, and its playback. Runs on the client tick: starts the download of new
 * media right away (that is the preload), plays the nearest {@code maxActive} screens and stops the others, keeps
 * players on the server's timeline, and tells the server how far its download and playback are. Screens of
 * players you hid are not drawn, played or downloaded.
 */
public final class ScreenRegistry {

	public static final ScreenRegistry INSTANCE = new ScreenRegistry();

	private static final int MAX_SCREENS = 256;
	private static final int REPORT_TICKS = 10;
	private static final int POSITION_TICKS = 20;
	private static final long APPEAR_QUIET = 3_000_000_000L;
	public static final long VANISH_NANOS = 250_000_000L;

	private final Map<UUID, ClientScreen> screens = new LinkedHashMap<>();
	/** Removed screens still shrinking away; drawn only, nothing plays. */
	private final List<ClientScreen> vanishing = new ArrayList<>();
	private ServerLink link;
	private long resetNanos;

	private ScreenRegistry() {
	}

	public void attach(ServerLink link) {
		this.link = link;
	}

	/** Screens to draw and to aim at: hidden ones are left out. */
	public Collection<ClientScreen> screens() {
		List<ClientScreen> shown = new ArrayList<>(screens.size());
		ClientConfig config = ClientConfig.get();
		for (ClientScreen screen : screens.values()) {
			if (!config.hidden(screen.info.owner())) {
				shown.add(screen);
			}
		}
		return shown;
	}

	public List<ClientScreen> vanishing() {
		long now = System.nanoTime();
		vanishing.removeIf(s -> now - s.vanishNanos > VANISH_NANOS);
		return vanishing;
	}

	public ClientScreen get(UUID id) {
		return screens.get(id);
	}

	// messages

	public void upsert(ScreenInfo info) {
		ClientScreen screen = screens.get(info.id());
		if (screen == null) {
			if (screens.size() >= MAX_SCREENS) {
				return;
			}
			screen = new ClientScreen(info);
			long now = System.nanoTime();
			// on joining a world everything is there at once: only screens put up later pop in
			screen.appearNanos = now - resetNanos > APPEAR_QUIET ? now : 0;
			screens.put(info.id(), screen);
			return;
		}
		boolean reshaped = Math.abs(screen.info.width() / screen.info.height() - info.width() / info.height()) > 0.01F;
		screen.info = info;
		if (reshaped) {
			// the texture has the old shape: start over with the new one
			disposePlayer(screen);
		}
	}

	public void remove(UUID id) {
		ClientScreen screen = screens.remove(id);
		if (screen != null) {
			dispose(screen);
			screen.vanishNanos = System.nanoTime();
			vanishing.add(screen);
		}
	}

	public void media(UUID id, int generation, MediaInfo media) {
		ClientScreen screen = screens.get(id);
		if (screen == null || !MediaInfo.safePath(media.file())
				|| !media.cover().isEmpty() && !MediaInfo.safePath(media.cover())) {
			return;
		}
		ru.deelter.absolutecinema.client.Debug.log("server: screen '{}' gets '{}' ({} s, {}), generation {}",
				screen.info.name(), media.title(), media.durationNanos() / 1_000_000_000L, media.file(), generation);
		dispose(screen);
		screen.generation = generation;
		screen.media = media;
		screen.solo = null;
		screen.viewers = List.of();
		screen.readySent = false;
		screen.coverRequested = false;
	}

	public void clearMedia(UUID id, int generation) {
		ClientScreen screen = screens.get(id);
		if (screen == null) {
			return;
		}
		dispose(screen);
		screen.generation = generation;
		screen.media = null;
		screen.phase = Phase.IDLE;
		screen.viewers = List.of();
	}

	public void timeline(UUID id, int generation, Phase phase, Timeline timeline) {
		ClientScreen screen = screens.get(id);
		if (screen == null) {
			return;
		}
		if (screen.generation != generation) {
			missed(screen, generation);
			return;
		}
		if (screen.phase != phase || screen.timeline.paused() != timeline.paused()
				|| Math.abs(screen.timeline.anchorPositionNanos() - timeline.anchorPositionNanos()) > 1_000_000_000L) {
			ru.deelter.absolutecinema.client.Debug.log("server: screen '{}' {} -> {}, at {} s{}", screen.info.name(),
					screen.phase, phase, timeline.anchorPositionNanos() / 1_000_000_000L,
					timeline.paused() ? ", paused" : "");
		}
		screen.phase = phase;
		screen.timeline = timeline;
	}

	public void queue(UUID id, int revision, int total, List<String> queue) {
		ClientScreen screen = screens.get(id);
		if (screen != null) {
			screen.queue = queue;
			screen.queueRevision = revision;
			screen.queueTotal = Math.max(total, queue.size());
		}
	}

	public void status(UUID id, ScreenStatus status, float progress) {
		ClientScreen known = screens.get(id);
		if (known != null && known.status != status) {
			ru.deelter.absolutecinema.client.Debug.log("server: screen '{}' status {} -> {}", known.info.name(),
					known.status, status);
		}
		ClientScreen screen = screens.get(id);
		if (screen != null) {
			screen.status = status;
			screen.statusProgress = Math.clamp(progress, 0F, 1F);
		}
	}

	/**
	 * The server talks about a newer media than this client knows: the message that changed it was lost. Ask for
	 * the screen again, at most every few seconds, instead of staying on the old video's last frame.
	 */
	private void missed(ClientScreen screen, int generation) {
		long now = System.nanoTime();
		if (generation > screen.generation && link != null && now - screen.resyncAt > 5_000_000_000L) {
			screen.resyncAt = now;
			ru.deelter.absolutecinema.client.Debug.log("screen {} is at generation {}, the server at {}: asking again",
					screen.info.name(), screen.generation, generation);
			UUID id = screen.id();
			link.send(ru.deelter.absolutecinema.sync.Protocol.C_RESYNC,
					out -> ru.deelter.absolutecinema.sync.Wire.writeUuid(out, id));
		}
	}

	public void viewers(UUID id, int generation, List<ClientScreen.Viewer> viewers) {
		ClientScreen screen = screens.get(id);
		if (screen != null && screen.generation != generation) {
			missed(screen, generation);
		}
		if (screen != null && screen.generation == generation) {
			screen.viewers = viewers;
			screen.viewersAt = System.nanoTime();
		}
	}

	/** Forgets everything: a world change, a disconnect, or the game closing. Stops every FFmpeg. */
	public void clear() {
		for (ClientScreen screen : screens.values()) {
			dispose(screen);
		}
		screens.clear();
		vanishing.clear();
		resetNanos = System.nanoTime();
		MediaCache.INSTANCE.stopAll();
		// whatever a screen lost track of: nothing may keep playing
		MediaPlayer.stopEverything();
		ru.deelter.absolutecinema.client.Immersion.reset();
	}

	/** New players for every screen, downloads kept: after a sound setting changed. */
	public void restartPlayers() {
		for (ClientScreen screen : screens.values()) {
			disposePlayer(screen);
		}
	}

	/** Drops every download and player; screens pick their media up again on the next tick. */
	public void restartMedia() {
		for (ClientScreen screen : screens.values()) {
			dispose(screen);
		}
		MediaCache.INSTANCE.stopAll();
		MediaPlayer.stopEverything();
	}

	/** A player's screens were hidden or shown again: stop what must not play. */
	public void refreshHidden() {
		ClientConfig config = ClientConfig.get();
		for (ClientScreen screen : screens.values()) {
			if (config.hidden(screen.info.owner())) {
				dispose(screen);
			}
		}
	}

	// watching on your own

	/** Leaves the shared timeline: from now on pause and seek only change what you see. */
	public void goSolo(ClientScreen screen) {
		if (screen.media == null || screen.solo != null) {
			return;
		}
		long now = System.nanoTime();
		long position = screen.player != null ? screen.player.position() : screen.timeline.anchorPositionNanos();
		boolean paused = screen.phase != Phase.PLAYING;
		screen.solo = new Timeline(position, now, 1.0, paused, screen.media.durationNanos(), screen.timeline.loop());
	}

	/** Back to where everyone else is. */
	public void rejoin(ClientScreen screen) {
		screen.solo = null;
	}

	public void soloPause(ClientScreen screen, boolean pause) {
		if (screen.solo != null) {
			screen.solo = screen.solo.withPaused(pause, System.nanoTime());
		}
	}

	public void soloSeek(ClientScreen screen, long position) {
		if (screen.solo != null) {
			screen.solo = screen.solo.seek(position, System.nanoTime());
		}
	}

	// tick

	public void tick(Minecraft mc) {
		if (mc.player == null || link == null) {
			return;
		}
		ClientConfig config = ClientConfig.get();
		Vec3 eye = mc.player.getEyePosition();
		URI relay = link.relay();
		Path ffmpeg = link.decoder();
		long localNow = System.nanoTime();
		long serverNow = link.clock().isReady() ? link.clock().toServer(localNow) : -1;
		float master = mc.options.getFinalSoundSourceVolume(SoundSource.RECORDS);
		if (mc.level != null && mc.level.getGameTime() % 10 == 0) {
			boolean check = ClientConfig.get().seeThroughBlocks;
			for (ClientScreen screen : screens.values()) {
				screen.inBlocks = check && screen.insideBlocks(mc.level);
			}
		}

		// the nearest screens with something on them play, the rest wait
		List<ClientScreen> candidates = new ArrayList<>();
		for (ClientScreen screen : screens.values()) {
			if (screen.media != null && !config.hidden(screen.info.owner())) {
				candidates.add(screen);
			}
		}
		candidates.sort(Comparator.comparingDouble(s -> distance(s, eye)));
		Set<ClientScreen> active = new HashSet<>();
		for (ClientScreen screen : candidates) {
			if (active.size() >= config.maxActive) {
				break;
			}
			if (distance(screen, eye) <= config.playDistance && screen.phase != Phase.IDLE) {
				active.add(screen);
			}
		}

		attend(mc, eye, config);

		boolean watching = false;
		for (ClientScreen screen : active) {
			// inside the sound's reach of something that plays
			watching |= screen.phase == Phase.PLAYING && screen.media != null
					&& screen.center().distanceTo(eye) <= screen.info.hearRadius();
		}
		ru.deelter.absolutecinema.client.Immersion.tick(mc, watching);

		for (ClientScreen screen : candidates) {
			if (relay == null) {
				break;
			}
			double distance = distance(screen, eye);
			// preload as soon as the screen is anywhere near
			if (screen.download == null && distance <= Math.max(config.preloadDistance, 8)) {
				// a live stream is not downloaded: the player reads the relay's playlist
				screen.download = screen.media.live() ? MediaCache.INSTANCE.live(relay.resolve(screen.media.file()))
						: MediaCache.INSTANCE.acquire(relay.resolve(screen.media.file()), screen.media.durationNanos());
			}
			if (screen.download != null && screen.download.failed() && mc.level != null
					&& mc.level.getGameTime() % 200 == 0) {
				// a failed download: let go and start a fresh one
				disposePlayer(screen);
				MediaCache.INSTANCE.release(screen.download);
				screen.download = MediaCache.INSTANCE.acquire(relay.resolve(screen.media.file()),
						screen.media.durationNanos());
			}
			if (screen.download != null) {
				pickSound(screen, relay, config);
			}
			if (screen.download != null && !screen.media.live()) {
				// the download keeps only a stretch ahead of where playback is, not the whole file
				long playhead = screen.player != null ? screen.player.position()
						: screen.solo != null ? screen.solo.positionAt(localNow)
						: serverNow >= 0 ? screen.timeline.positionAt(serverNow) : -1;
				screen.download.playhead(playhead);
				if (screen.audioDownload != null) {
					screen.audioDownload.playhead(playhead);
				}
			}
			boolean wanted = config.playback && ffmpeg != null && serverNow >= 0 && screen.download != null
					&& active.contains(screen);
			if (!wanted && screen.player != null) {
				disposePlayer(screen);
			}
			if (wanted && screen.player == null) {
				int[] size = textureSize(screen.info, config.qualityHeight());
				screen.player = new MediaPlayer(ffmpeg, screen.download, screen.audioDownload, screen.media.audioOnly(),
						size[0], size[1], screen.media.durationNanos(), screen.media.live());
			}
			if (screen.player != null) {
				follow(screen, serverNow, localNow);
				volume(screen, eye, master, config);
			}
			report(screen, config);
		}
	}

	/** How near the screen is, or the nearest of its mirrors: a billboard's back needs the front's picture. */
	private double distance(ClientScreen screen, Vec3 eye) {
		double nearest = edgeDistance(screen, eye);
		for (ClientScreen other : screens.values()) {
			if (screen.info.id().equals(other.info.mirrorOf())) {
				nearest = Math.min(nearest, edgeDistance(other, eye));
			}
		}
		return nearest;
	}

	private static double edgeDistance(ClientScreen screen, Vec3 eye) {
		return Math.sqrt(screen.center().distanceToSqr(eye))
				- Math.max(screen.info.width(), screen.info.height()) / 2.0;
	}

	/** The screen whose picture this one shows: itself, or the one it mirrors when that is known. */
	public ClientScreen content(ClientScreen screen) {
		if (screen.info.mirrorOf() == null) {
			return screen;
		}
		ClientScreen main = screens.get(screen.info.mirrorOf());
		return main == null ? screen : main;
	}

	private void follow(ClientScreen screen, long serverNow, long localNow) {
		if (screen.solo != null) {
			screen.player.sync(screen.solo.positionAt(localNow), screen.solo.paused(), 0);
			return;
		}
		Timeline timeline = screen.timeline;
		boolean paused = timeline.paused() || screen.phase != Phase.PLAYING;
		long playAt = 0;
		if (!paused && timeline.anchorServerNanos() > serverNow) {
			playAt = localNow + (timeline.anchorServerNanos() - serverNow);
		}
		screen.player.sync(timeline.positionAt(serverNow), paused, playAt);
	}

	/** The screen that has your attention: the last one looked at, until another is or you leave its sound. */
	private UUID attended;

	/**
	 * Screens stand close together (players hang small ones next to the big one): the one you look at keeps its
	 * sound, the others get {@code focusQuieter} percent quieter, and with immersion on, quieter by that percent
	 * too, down to silence at 100 %. Mirrors of the watched screen count as it.
	 */
	private void attend(Minecraft mc, Vec3 eye, ClientConfig config) {
		Vec3 look = mc.player.getViewVector(1F);
		for (ClientScreen screen : screens.values()) {
			if (screen.media != null && screen.phase != Phase.IDLE && screen.hit(eye, look, 128) != null) {
				attended = screen.info.mirrorOf() != null && screens.containsKey(screen.info.mirrorOf())
						? screen.info.mirrorOf() : screen.info.id();
				break;
			}
		}
		ClientScreen focus = attended == null ? null : screens.get(attended);
		if (focus == null || focus.media == null || focus.phase == Phase.IDLE
				|| focus.center().distanceTo(eye) > focus.info.hearRadius()) {
			attended = null;
			focus = null;
		}
		float quieter = focus == null ? 0F
				: Math.max(config.focusQuieter / 100F, ru.deelter.absolutecinema.client.Immersion.level());
		for (ClientScreen screen : screens.values()) {
			boolean mine = focus == null || screen == focus || attended.equals(screen.info.mirrorOf());
			float target = mine ? 1F : 1F - quieter;
			// about half a second either way, no jump
			screen.duck = target > screen.duck ? Math.min(target, screen.duck + 0.1F)
					: Math.max(target, screen.duck - 0.1F);
		}
	}

	private void volume(ClientScreen screen, Vec3 eye, float master, ClientConfig config) {
		ScreenInfo info = screen.info;
		float base = master * info.volume() * config.volume / 100F
				* config.screenVolumes.getOrDefault(info.id().toString(), 100) / 100F * screen.duck;
		double distance = Math.sqrt(screen.center().distanceToSqr(eye));
		float reference = Math.max(1F, Math.max(info.width(), info.height()) / 2F);
		if (config.spatialAudio) {
			screen.player.setVolume(base);
			screen.player.setSoundPosition(true, info.x(), info.y(), info.z(), reference, info.hearRadius());
		} else {
			double fade = distance <= reference ? 1.0
					: Math.max(0.0, 1.0 - (distance - reference) / Math.max(1.0, info.hearRadius() - reference));
			screen.player.setVolume((float) (base * fade));
			screen.player.setSoundPosition(false, 0, 0, 0, 1F, 1F);
		}
	}

	/** Tells the server how much is downloaded and where playback is. */
	private void report(ClientScreen screen, ClientConfig config) {
		if (--screen.ticksToReport > 0 || screen.download == null) {
			return;
		}
		long duration = screen.media.durationNanos();
		// with the sound in another language both must have arrived: the slower one counts
		float progress = screen.audioDownload == null ? screen.download.progress()
				: Math.min(screen.download.progress(), screen.audioDownload.progress());
		boolean complete = screen.download.complete()
				&& (screen.audioDownload == null || screen.audioDownload.complete());
		long buffered = duration > 0 ? (long) (duration * (double) progress) : 0;
		boolean ready = screen.media.live() || complete
				|| duration > 0 && buffered >= Math.min(duration, config.readySeconds * 1_000_000_000L);
		UUID id = screen.id();
		int generation = screen.generation;
		boolean playing = screen.player != null && screen.phase == Phase.PLAYING;
		if (screen.phase == Phase.LOADING || !screen.readySent) {
			screen.readySent = ready;
			link.send(Protocol.C_BUFFER, out -> {
				Wire.writeUuid(out, id);
				out.writeInt(generation);
				out.writeLong(buffered);
				out.writeBoolean(ready);
			});
			screen.ticksToReport = REPORT_TICKS;
			// playing while still short of the "ready" buffer (the start didn't wait for everyone): the place
			// must still go out, or the others saw only the downloaded amount, as if this viewer were far behind
			if (!playing) {
				return;
			}
		}
		if (playing) {
			long position = screen.player.position();
			link.send(Protocol.C_POSITION, out -> {
				Wire.writeUuid(out, id);
				out.writeInt(generation);
				out.writeLong(position);
			});
		}
		screen.ticksToReport = screen.readySent ? POSITION_TICKS : REPORT_TICKS;
	}

	/** Texture of the screen's shape, {@code quality} pixels high, both sides even, at most 1920 wide. */
	static int[] textureSize(ScreenInfo info, int quality) {
		double aspect = info.width() / info.height();
		int height = quality;
		int width = (int) Math.round(height * aspect);
		if (width > 1920) {
			width = 1920;
			height = (int) Math.round(width / aspect);
		}
		return new int[]{Math.max(16, width & ~1), Math.max(16, height & ~1)};
	}

	private void disposePlayer(ClientScreen screen) {
		if (screen.player != null) {
			screen.player.close();
			screen.player = null;
		}
		ScreenTextures.releaseVideo(screen);
	}

	/**
	 * Which sound plays: the main file's, or another language's when one is wanted and the server has it. A change
	 * (the setting, or a failed download) starts the player again with the other sound, picture and place kept.
	 */
	private void pickSound(ClientScreen screen, java.net.URI relay, ClientConfig config) {
		if (screen.audioDownload != null && screen.audioDownload.failed()) {
			ru.deelter.absolutecinema.client.Debug.log("sound in '{}' failed ({}): the original plays",
					screen.audioTrack, screen.audioDownload.error());
			screen.audioTrackFailed = true;
		}
		String track = screen.audioTrackFailed || screen.media.audioOnly() ? null
				: screen.media.trackFor(config.wantedAudioLanguage());
		if (java.util.Objects.equals(track, screen.audioTrack)) {
			return;
		}
		disposePlayer(screen);
		MediaCache.INSTANCE.release(screen.audioDownload);
		screen.audioDownload = null;
		screen.audioTrack = null;
		String file = track == null ? null : MediaInfo.trackFile(screen.media.file(), track);
		if (file != null && MediaInfo.safePath(file)) {
			screen.audioTrack = track;
			screen.audioDownload = MediaCache.INSTANCE.acquire(relay.resolve(file), screen.media.durationNanos());
			ru.deelter.absolutecinema.client.Debug.log("screen '{}': sound in '{}'", screen.info.name(), track);
		}
	}

	private void dispose(ClientScreen screen) {
		disposePlayer(screen);
		MediaCache.INSTANCE.release(screen.download);
		screen.download = null;
		MediaCache.INSTANCE.release(screen.audioDownload);
		screen.audioDownload = null;
		screen.audioTrack = null;
		screen.audioTrackFailed = false;
		screen.coverRequested = false;
		ScreenTextures.releaseCover(screen);
	}

	/** Drops screens whose remove animation finished; also called when nothing else ticks. */
	public void cleanVanished() {
		long now = System.nanoTime();
		for (Iterator<ClientScreen> it = vanishing.iterator(); it.hasNext(); ) {
			if (now - it.next().vanishNanos > VANISH_NANOS) {
				it.remove();
			}
		}
	}
}
