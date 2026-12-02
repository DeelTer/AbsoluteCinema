package ru.deelter.absolutecinema.plugin.screen;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.slf4j.Logger;
import ru.deelter.absolutecinema.plugin.CinemaPlugin;
import ru.deelter.absolutecinema.plugin.net.ClientRegistry;
import ru.deelter.absolutecinema.plugin.relay.MediaEntry;
import ru.deelter.absolutecinema.plugin.relay.MediaImporter;
import ru.deelter.absolutecinema.plugin.relay.MediaSource;
import ru.deelter.absolutecinema.sync.Phase;
import ru.deelter.absolutecinema.sync.Protocol;
import ru.deelter.absolutecinema.sync.ScreenInfo;
import ru.deelter.absolutecinema.sync.ScreenStatus;
import ru.deelter.absolutecinema.sync.Timeline;
import ru.deelter.absolutecinema.sync.WindowPose;
import ru.deelter.absolutecinema.sync.Wire;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Every screen and what it plays, on the main thread.
 * <p>
 * Playback of new media: the server loads it ({@link ScreenStatus#DOWNLOADING}), then tells viewers, who download
 * it from the relay and report how much they have ({@link ScreenStatus#BUFFERING}). Once {@code sync.ready-share}
 * of them are ready, or {@code sync.ready-timeout-seconds} passed, the timeline starts a moment in the future so
 * everyone starts on the same frame. From then on clients follow the timeline on their own; the server only sends
 * it again when it changes and passes on where each viewer is, for the bar with heads under the screen.
 */
public final class ScreenManager {

	private final CinemaPlugin plugin;
	private final Logger logger;
	private final ClientRegistry clients;
	private final MediaImporter importer;
	private final ScreenStorage storage;
	private final Map<UUID, CinemaScreen> screens = new LinkedHashMap<>();
	private final Map<UUID, Set<UUID>> known = new HashMap<>();
	private final Map<UUID, UUID> windows = new HashMap<>();
	private final Map<UUID, Long> lastImport = new HashMap<>();
	/** Pose messages: a bucket of 3 that refills 10 a second per player. */
	private final Map<UUID, double[]> poseTokens = new HashMap<>();
	private final Map<UUID, Long> lastCreate = new HashMap<>();
	private final Map<UUID, Long> lastProposal = new HashMap<>();
	/** Players without admin rights may have one import running at a time. */
	private final Set<UUID> importing = new HashSet<>();
	private final VoteManager votes;
	private final ru.deelter.absolutecinema.plugin.relay.LiveStreams lives;
	private SyncSettings settings;
	private long ticks;

	public ScreenManager(CinemaPlugin plugin, ClientRegistry clients, MediaImporter importer, ScreenStorage storage,
	                     SyncSettings settings, ru.deelter.absolutecinema.plugin.relay.LiveStreams lives) {
		this.lives = lives;
		this.plugin = plugin;
		this.logger = plugin.getSLF4JLogger();
		this.clients = clients;
		this.importer = importer;
		this.storage = storage;
		this.settings = settings;
		this.votes = new VoteManager(plugin, this);
	}

	public void configure(SyncSettings settings) {
		this.settings = settings;
	}

	public SyncSettings settings() {
		return settings;
	}

	// queries

	public Collection<CinemaScreen> screens() {
		return screens.values();
	}

	public List<CinemaScreen> fixedScreens() {
		return screens.values().stream().filter(s -> !s.personal())
				.sorted(Comparator.comparing(CinemaScreen::getName)).toList();
	}

	public CinemaScreen byName(String name) {
		for (CinemaScreen screen : screens.values()) {
			if (!screen.personal() && screen.getName().equalsIgnoreCase(name)) {
				return screen;
			}
		}
		return null;
	}

	public CinemaScreen nearest(Location location, double maxDistance) {
		CinemaScreen best = null;
		double bestDistance = maxDistance * maxDistance;
		for (CinemaScreen screen : screens.values()) {
			if (screen.personal() || !screen.in(location.getWorld())) {
				continue;
			}
			double distance = screen.distanceSquared(location);
			if (distance <= bestDistance) {
				best = screen;
				bestDistance = distance;
			}
		}
		return best;
	}

	public CinemaScreen window(Player player) {
		UUID id = windows.get(player.getUniqueId());
		return id == null ? null : screens.get(id);
	}

	/** {@link #pinnedMedia()} kept up to date each second, for threads other than the main one. */
	private volatile Set<String> pinnedSnapshot = Set.of();

	public Set<String> pinnedMediaSnapshot() {
		return pinnedSnapshot;
	}

	/** Keys of media screens hold, which the cache must keep. */
	public Set<String> pinnedMedia() {
		Set<String> keys = new HashSet<>();
		for (CinemaScreen screen : screens.values()) {
			if (screen.getMedia() != null && !screen.getMedia().live()) {
				keys.add(screen.getMedia().key());
			}
		}
		return keys;
	}

	public static long now() {
		return System.nanoTime();
	}

	// lifecycle of screens

	public void load() {
		try {
			Set<String> names = new HashSet<>();
			for (ScreenStorage.Row row : storage.loadAll()) {
				if (!names.add(row.name().toLowerCase(Locale.ROOT))) {
					logger.warn("Two screens are named {}, removing the extra one {}", row.name(), row.id());
					storage.delete(row.id());
					continue;
				}
				CinemaScreen screen = new CinemaScreen(row.id(), row.name(), null);
				screen.setWorld(row.world());
				screen.setX(row.x());
				screen.setY(row.y());
				screen.setZ(row.z());
				screen.setYaw(row.yaw());
				screen.setPitch(row.pitch());
				screen.setWidth(ScreenInfo.clampSize(row.width()));
				screen.setHeight(ScreenInfo.clampSize(row.height()));
				screen.setCurve(ScreenInfo.clampCurve(row.curve()));
				screen.setVolume(Math.clamp(row.volume(), 0F, 2F));
				screen.setHearRadius(Math.clamp(row.radius(), 1, 512));
				screen.setLoop(row.loop());
				screen.setLocked(row.locked());
				screen.setRepeatQueue(row.repeatQueue());
				screen.setGuarded(row.guarded());
				if (row.mirrorOf() != null && !row.mirrorOf().isBlank()) {
					try {
						screen.setMirrorOf(UUID.fromString(row.mirrorOf()));
					} catch (IllegalArgumentException ignored) {
						// not an id: plays on its own
					}
				}
				if (row.queue() != null && !row.queue().isBlank()) {
					screen.getQueue().addAll(List.of(row.queue().split("\n")));
				}
				screens.put(screen.getId(), screen);
				if (row.mediaKey() != null && !row.mediaKey().isBlank()) {
					MediaEntry entry = importer.library().find(row.mediaKey());
					if (entry != null) {
						long position = row.positionMs() * 1_000_000L;
						showMedia(screen, entry, position, settings.resumeAfterRestart());
					} else if (!screen.getQueue().isEmpty() && settings.resumeAfterRestart()) {
						// what played is gone (cleaned away, or a live stream): go on with the queue
						Bukkit.getScheduler().runTask(plugin, () -> {
							if (screens.containsKey(screen.getId()) && screen.getMedia() == null) {
								skip(screen);
							}
						});
					}
				}
			}
			logger.info("Loaded {} screens", screens.size());
		} catch (Exception e) {
			logger.error("Cannot load screens", e);
		}
	}

	public CinemaScreen createFixed(String name, Location center, float yaw, float pitch, float width, float height,
	                                 float curve) {
		CinemaScreen screen = new CinemaScreen(UUID.randomUUID(), name, null);
		screen.place(center, yaw, pitch);
		screen.setWidth(ScreenInfo.clampSize(width));
		screen.setHeight(ScreenInfo.clampSize(height));
		screen.setCurve(ScreenInfo.clampCurve(curve));
		screen.setHearRadius(Math.max(48, (int) Math.ceil(width * 8)));
		screens.put(screen.getId(), screen);
		changed(screen);
		return screen;
	}

	public void remove(CinemaScreen screen) {
		for (CinemaScreen mirror : List.copyOf(screens.values())) {
			if (screen.getId().equals(mirror.getMirrorOf())) {
				unlink(mirror);
			}
		}
		releaseLive(screen);
		queueSent.remove(screen.getId());
		queueRevision.remove(screen.getId());
		queueFailures.remove(screen.getId());
		preloaded.remove(screen.getId());
		screens.remove(screen.getId());
		votes.forget(screen.getId());
		screen.nextTicket();
		if (screen.personal()) {
			windows.remove(screen.getOwner());
		} else {
			storage.delete(screen.getId());
		}
		byte[] message = ClientRegistry.encode(Protocol.S_SCREEN_REMOVE, out -> Wire.writeUuid(out, screen.getId()));
		for (Map.Entry<UUID, Set<UUID>> entry : known.entrySet()) {
			if (entry.getValue().remove(screen.getId())) {
				Player player = Bukkit.getPlayer(entry.getKey());
				if (player != null) {
					clients.sendRaw(player, message);
				}
			}
		}
	}

	/** Sends the new placement or settings to everyone who sees the screen, and stores it. */
	public void changed(CinemaScreen screen) {
		broadcast(screen, screenMessage(screen));
		save(screen);
	}

	private void save(CinemaScreen screen) {
		syncQueue(screen);
		if (screen.personal()) {
			return;
		}
		long now = now();
		storage.save(new ScreenStorage.Row(screen.getId(), screen.getName(), screen.getWorld(), screen.getX(),
				screen.getY(), screen.getZ(), screen.getYaw(), screen.getPitch(), screen.getWidth(), screen.getHeight(),
				screen.getCurve(), screen.getVolume(), screen.getHearRadius(), screen.isLoop(),
				screen.getMedia() == null ? null : screen.getMedia().key(),
				screen.getMedia() == null ? 0 : screen.positionNanos(now) / 1_000_000L,
				String.join("\n", screen.getQueue()), screen.isLocked(), screen.isRepeatQueue(),
				screen.getMirrorOf() == null ? null : screen.getMirrorOf().toString(), screen.isGuarded()));
	}

	public void saveAll() {
		for (CinemaScreen screen : screens.values()) {
			save(screen);
		}
	}

	// playback

	/**
	 * Loads the source and plays it once ready. {@code done} runs on the main thread with the entry or the error.
	 */
	public void play(CinemaScreen screen, MediaSource source, BiConsumer<MediaEntry, Throwable> done) {
		long ticket = screen.nextTicket();
		setStatus(screen, ScreenStatus.DOWNLOADING, 0);
		importer.load(source, (status, progress) -> Bukkit.getScheduler().runTask(plugin, () -> {
			if (screen.getLoadTicket() == ticket && screens.containsKey(screen.getId())) {
				setStatus(screen, status, progress);
			}
		})).whenComplete((entry, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
			Throwable cause = error != null && error.getCause() != null ? error.getCause() : error;
			if (screen.getLoadTicket() != ticket || !screens.containsKey(screen.getId())) {
				if (done != null) {
					done.accept(entry, cause);
				}
				return;
			}
			if (cause != null && MediaImporter.isLive(cause)) {
				startLive(screen, source, ticket, done);
				return;
			}
			if (cause != null) {
				setStatus(screen, ScreenStatus.FAILED, 0);
				logger.warn("Cannot load {} for screen {}: {}", source.target(), screen.getName(), cause.getMessage());
			} else {
				showMedia(screen, entry, 0, true);
				save(screen);
			}
			if (done != null) {
				done.accept(entry, cause);
			}
		}));
	}

	/** Relays a live stream to the screen instead of downloading it. */
	private void startLive(CinemaScreen screen, MediaSource source, long ticket, BiConsumer<MediaEntry, Throwable> done) {
		setStatus(screen, ScreenStatus.DOWNLOADING, 0);
		lives.start(source, screen.getId(), importer.settings(),
				key -> Bukkit.getScheduler().runTask(plugin, () -> liveEnded(key))).whenComplete((entry, error) ->
				Bukkit.getScheduler().runTask(plugin, () -> {
					Throwable cause = error != null && error.getCause() != null ? error.getCause() : error;
					boolean current = screen.getLoadTicket() == ticket && screens.containsKey(screen.getId());
					if (!current) {
						if (entry != null) {
							lives.release(entry.key(), screen.getId());
						}
					} else if (cause != null) {
						setStatus(screen, ScreenStatus.FAILED, 0);
						logger.warn("Cannot relay live {} for screen {}: {}", source.target(), screen.getName(),
								cause.getMessage());
					} else {
						showMedia(screen, entry, 0, true);
					}
					if (done != null) {
						done.accept(entry, cause);
					}
				}));
	}

	/** A broadcast ended: its screens move on to their queue, or show it ended. */
	private void liveEnded(String key) {
		for (CinemaScreen screen : List.copyOf(screens.values())) {
			MediaEntry media = screen.getMedia();
			if (media == null || !media.live() || !media.key().equals(key)) {
				continue;
			}
			screen.setPhase(Phase.ENDED);
			broadcastTimeline(screen);
			if (!screen.getQueue().isEmpty()) {
				skip(screen);
			}
		}
	}

	/** Lets go of the live stream the screen shows, if any, when it gets something else. */
	private void releaseLive(CinemaScreen screen) {
		MediaEntry media = screen.getMedia();
		if (media != null && media.live()) {
			lives.release(media.key(), screen.getId());
		}
	}

	/** Puts loaded media on the screen and starts waiting for viewers. */
	private void showMedia(CinemaScreen screen, MediaEntry entry, long fromNanos, boolean autoStart) {
		if (screen.getMedia() != null && !screen.getMedia().key().equals(entry.key())) {
			releaseLive(screen);
		}
		screen.setMedia(entry);
		screen.setGeneration(screen.getGeneration() + 1);
		screen.getViewers().clear();
		long now = now();
		screen.setTimeline(Timeline.paused(fromNanos, now, entry.durationNanos(), screen.isLoop()));
		screen.setPhase(autoStart ? Phase.LOADING : Phase.PAUSED);
		screen.setReadyDeadlineNanos(now + settings.readyTimeoutNanos());
		screen.setStatus(autoStart ? ScreenStatus.BUFFERING : ScreenStatus.NONE);
		screen.setStatusProgress(0);
		importer.library().touch(entry.key());
		broadcast(screen, mediaMessage(screen));
		broadcastTimeline(screen);
		broadcastStatus(screen);
	}

	public boolean enqueue(CinemaScreen screen, String input) {
		return enqueue(screen, input, null);
	}

	/** @param owner who asked, null for admins' commands and the server */
	boolean enqueue(CinemaScreen screen, String input, UUID owner) {
		if (screen.getQueue().size() >= 100) {
			return false;
		}
		screen.getQueue().addLast(input);
		screen.addOwner(input, owner);
		save(screen);
		return true;
	}

	/**
	 * How many more items a player may add to a server screen's queue: {@code votes.queue-per-player} of their
	 * own at a time, so one player (or one playlist) can't take the whole queue. No limit for admins, on players'
	 * own screens, or with 0.
	 */
	private int queueAllowance(Player player, CinemaScreen screen) {
		int limit = plugin.getConfig().getInt("votes.queue-per-player", 15);
		if (limit <= 0 || screen.personal() || player.hasPermission("absolutecinema.admin")) {
			return Integer.MAX_VALUE;
		}
		return Math.max(0, limit - screen.queuedBy(player.getUniqueId()));
	}

	public void pause(CinemaScreen screen) {
		if (screen.getMedia() == null || screen.getPhase() == Phase.PAUSED) {
			return;
		}
		screen.setTimeline(screen.getTimeline().withPaused(true, now()));
		screen.setPhase(Phase.PAUSED);
		broadcastTimeline(screen);
		save(screen);
	}

	public void resume(CinemaScreen screen) {
		if (screen.getMedia() == null || screen.getPhase() == Phase.PLAYING) {
			return;
		}
		if (screen.getPhase() == Phase.ENDED) {
			seek(screen, 0);
			return;
		}
		start(screen, screen.positionNanos(now()));
	}

	public void seek(CinemaScreen screen, long positionNanos) {
		if (screen.getMedia() == null || screen.getMedia().live()) {
			return;
		}
		long duration = screen.getMedia().durationNanos();
		long target = duration > 0 ? Math.clamp(positionNanos, 0, duration) : Math.max(0, positionNanos);
		if (screen.getPhase() == Phase.PLAYING || screen.getPhase() == Phase.ENDED) {
			start(screen, target);
		} else {
			screen.setTimeline(screen.getTimeline().seek(target, now()));
			broadcastTimeline(screen);
		}
		save(screen);
	}

	public void stop(CinemaScreen screen) {
		releaseLive(screen);
		screen.setRepeatQueue(false);
		screen.nextTicket();
		screen.setMedia(null);
		screen.setGeneration(screen.getGeneration() + 1);
		screen.setPhase(Phase.IDLE);
		screen.getViewers().clear();
		screen.setTimeline(Timeline.paused(0, now(), 0, false));
		screen.setStatus(ScreenStatus.NONE);
		broadcast(screen, ClientRegistry.encode(Protocol.S_MEDIA_CLEAR, out -> {
			Wire.writeUuid(out, screen.getId());
			out.writeInt(screen.getGeneration());
		}));
		broadcastStatus(screen);
		save(screen);
	}

	/** @return whether something from the queue starts */
	/** Queued videos that failed in a row, per screen: after this many the queue stops trying. */
	private static final int QUEUE_FAILURES = 5;
	private final Map<UUID, Integer> queueFailures = new HashMap<>();

	public boolean skip(CinemaScreen screen) {
		String next = screen.getQueue().pollFirst();
		while (next != null) {
			MediaSource source = MediaSource.parse(next, importer.settings().directLinks());
			if (source != null) {
				if (screen.isRepeatQueue()) {
					// a playlist: what starts now comes round again at the end
					screen.getQueue().addLast(next);
				}
				play(screen, source, (entry, error) -> {
					// a queued video that can't load (protected, removed, private) must not stop the queue
					if (error == null) {
						queueFailures.remove(screen.getId());
					} else if (screen.getStatus() == ScreenStatus.FAILED && screens.containsKey(screen.getId())
							&& !screen.getQueue().isEmpty()
							&& queueFailures.merge(screen.getId(), 1, Integer::sum) <= QUEUE_FAILURES) {
						logger.info("Skipping {} on {}: {}", source.target(), screen.getName(), error.getMessage());
						skip(screen);
					}
				});
				save(screen);
				return true;
			}
			next = screen.getQueue().pollFirst();
		}
		stop(screen);
		return false;
	}

	/** Only admins may change what plays; players see the screen locked in the menu. */
	public void setLocked(CinemaScreen screen, boolean locked) {
		screen.setLocked(locked);
		votes.forget(screen.getId());
		changed(screen);
	}

	/**
	 * Plays the given inputs in order and then from the start again, forever.
	 *
	 * @return how many were queued
	 */
	public int playlist(CinemaScreen screen, List<String> inputs) {
		screen.getQueue().clear();
		screen.getQueue().addAll(inputs.subList(0, Math.min(inputs.size(), 100)));
		screen.setRepeatQueue(!inputs.isEmpty());
		if (!inputs.isEmpty()) {
			skip(screen);
		}
		save(screen);
		return Math.min(inputs.size(), 100);
	}

	public void setLoop(CinemaScreen screen, boolean loop) {
		screen.setLoop(loop);
		if (screen.getMedia() != null) {
			Timeline t = screen.getTimeline();
			long now = now();
			screen.setTimeline(new Timeline(t.positionAt(now), now, t.rate(), t.paused(), t.durationNanos(), loop));
			broadcastTimeline(screen);
		}
		save(screen);
	}

	private void start(CinemaScreen screen, long fromNanos) {
		long startAt = now() + settings.startDelayNanos();
		MediaEntry media = screen.getMedia();
		screen.setTimeline(new Timeline(fromNanos, startAt, 1.0, false, media.durationNanos(), screen.isLoop()));
		screen.setPhase(Phase.PLAYING);
		screen.setStatus(ScreenStatus.NONE);
		broadcastTimeline(screen);
		broadcastStatus(screen);
	}

	private void setStatus(CinemaScreen screen, ScreenStatus status, float progress) {
		boolean same = screen.getStatus() == status && Math.abs(screen.getStatusProgress() - progress) < 0.02F;
		if (same) {
			return;
		}
		screen.setStatus(status);
		screen.setStatusProgress(progress);
		broadcastStatus(screen);
	}

	// personal windows

	public CinemaScreen openWindow(Player player, MediaSource source, BiConsumer<MediaEntry, Throwable> done) {
		CinemaScreen window = window(player);
		if (window == null) {
			window = createOwn(player, 1.6F, 0.9F, 0F);
		}
		play(window, source, done);
		return window;
	}

	/**
	 * Puts the player's own screen in front of their eyes, or moves the one they have there with the new shape.
	 * One per player: it belongs to them, not to the server, and is never stored.
	 */
	public CinemaScreen createOwn(Player player, float width, float height, float curve) {
		CinemaScreen window = window(player);
		boolean fresh = window == null;
		if (fresh) {
			window = new CinemaScreen(UUID.randomUUID(), player.getName(), player.getUniqueId());
			window.setOwnerName(player.getName());
			window.setHearRadius(settings.windowHearRadius());
			window.setShared(settings.windowSharing() && settings.windowSharedByDefault());
		}
		Location eye = player.getEyeLocation();
		Vector look = eye.getDirection().normalize();
		double distance = Math.clamp(width * 1.2, 1.5, settings.windowMaxDistance() - 1.0);
		float clampedHeight = Math.clamp(height, ScreenInfo.MIN_SIZE, settings.windowMaxWidth());
		Location center = eye.clone().add(look.multiply(distance));
		// the handle hangs under the picture: lift the window until it is out of the ground, or it can't be grabbed
		double under = clampedHeight / 2.0 + 0.6;
		for (int step = 0; step < 16 && center.clone().subtract(0, under, 0).getBlock().isSolid(); step++) {
			center.add(0, 0.25, 0);
		}
		window.place(center, eye.getYaw() + 180F, -eye.getPitch());
		window.setWidth(Math.clamp(width, ScreenInfo.MIN_SIZE, settings.windowMaxWidth()));
		window.setHeight(clampedHeight);
		window.setCurve(ScreenInfo.clampCurve(curve));
		window.setOwnerSeenNanos(now());
		if (fresh) {
			screens.put(window.getId(), window);
			windows.put(player.getUniqueId(), window.getId());
		}
		changed(window);
		return window;
	}

	public void closeWindow(Player player) {
		CinemaScreen window = window(player);
		if (window != null) {
			remove(window);
		}
	}

	public boolean shareWindow(Player player, boolean shared) {
		CinemaScreen window = window(player);
		if (window == null || shared && !settings.windowSharing()) {
			return false;
		}
		window.setShared(shared);
		refreshKnown(player.getWorld());
		return true;
	}

	// messages from clients

	public void onBuffer(Player player, UUID screenId, int generation, long bufferedNanos, boolean ready) {
		CinemaScreen screen = screens.get(screenId);
		if (screen == null || screen.getGeneration() != generation || !knows(player, screen)) {
			return;
		}
		CinemaScreen.Viewer viewer = screen.viewer(player.getUniqueId());
		viewer.bufferedNanos = Math.max(0, bufferedNanos);
		viewer.ready = ready;
		viewer.lastHeardNanos = now();
	}

	public void onPosition(Player player, UUID screenId, int generation, long positionNanos) {
		CinemaScreen screen = screens.get(screenId);
		if (screen == null || screen.getGeneration() != generation || !knows(player, screen)) {
			return;
		}
		CinemaScreen.Viewer viewer = screen.viewer(player.getUniqueId());
		// whatever a client claims stays on the timeline: no overflow when carried forward
		long duration = screen.getMedia() == null ? 0 : screen.getMedia().durationNanos();
		viewer.positionNanos = Math.clamp(positionNanos, 0, duration > 0 ? duration : 7L * 24 * 3600 * 1_000_000_000L);
		viewer.positionAtNanos = now();
		viewer.lastHeardNanos = viewer.positionAtNanos;
	}

	public void onWindowPose(Player player, WindowPose pose) {
		long now = now();
		double[] bucket = poseTokens.computeIfAbsent(player.getUniqueId(), ignored -> new double[]{3, now});
		bucket[0] = Math.min(3, bucket[0] + (now - bucket[1]) / 100_000_000.0);
		bucket[1] = now;
		if (bucket[0] < 1) {
			return;
		}
		bucket[0]--;
		CinemaScreen window = window(player);
		if (window == null) {
			return;
		}
		Location eye = player.getEyeLocation();
		double dx = pose.x() - eye.getX();
		double dy = pose.y() - eye.getY();
		double dz = pose.z() - eye.getZ();
		double max = settings.windowMaxDistance();
		if (dx * dx + dy * dy + dz * dz > max * max) {
			return;
		}
		float width = Math.clamp(pose.width(), ScreenInfo.MIN_SIZE, settings.windowMaxWidth());
		float height = Math.clamp(pose.height(), ScreenInfo.MIN_SIZE, settings.windowMaxWidth());
		window.place(new Location(player.getWorld(), pose.x(), pose.y(), pose.z()), pose.yaw(),
				Math.clamp(pose.pitch(), -90F, 90F));
		window.setWidth(width);
		window.setHeight(height);
		// sharing is changed only by /window share, never by a pose the client sends
		byte[] message = screenMessage(window);
		for (Player viewer : knowers(window)) {
			if (!viewer.equals(player)) {
				clients.sendRaw(viewer, message);
			}
		}
	}

	public boolean mayControl(Player player, CinemaScreen screen) {
		if (player.hasPermission("absolutecinema.admin")) {
			// an admin can stop, skip or take away any screen, a player's window too (a stuck or unwanted one)
			return true;
		}
		if (screen.isLocked()) {
			return false;
		}
		return screen.personal() ? player.getUniqueId().equals(screen.getOwner())
				: player.hasPermission("absolutecinema.control");
	}

	/**
	 * On a server screen that others watch too, skipping, clearing and playing at once go to a vote even for players
	 * with rights: one of them can't throw away what the rest watch. Adding to the queue stays free (it waits its
	 * turn), and admins are never asked.
	 */
	private boolean sharedVote(Player player, CinemaScreen screen) {
		return !screen.personal() && !player.hasPermission("absolutecinema.admin") && votes.enabled()
				&& plugin.getConfig().getBoolean("votes.shared-screens", true) && audience(screen).size() >= 2;
	}

	public void onControl(Player player, UUID screenId, byte action, long argument) {
		CinemaScreen screen = controlled(screens.get(screenId));
		if (screen == null || !knows(player, screen)) {
			return;
		}
		if (action == Protocol.ACTION_CLAIM) {
			claim(player, screen);
			return;
		}
		if (!mayControl(player, screen)) {
			if (action != Protocol.ACTION_REMOVE && action != Protocol.ACTION_LOOP_ON && action != Protocol.ACTION_LOOP_OFF) {
				if (tooSoon(lastProposal, player, settings.importCooldownNanos())) {
					return;
				}
				votes.propose(player, screen, new VoteManager.Proposal(action, argument, null, false));
			}
			return;
		}
		if ((action == Protocol.ACTION_SKIP || action == Protocol.ACTION_STOP) && screen.getMedia() != null
				&& sharedVote(player, screen)) {
			if (!tooSoon(lastProposal, player, settings.importCooldownNanos())) {
				votes.propose(player, screen, new VoteManager.Proposal(action, argument, null, false));
			}
			return;
		}
		switch (action) {
			case Protocol.ACTION_PAUSE -> pause(screen);
			case Protocol.ACTION_RESUME -> resume(screen);
			case Protocol.ACTION_SEEK -> seek(screen, argument);
			case Protocol.ACTION_STOP -> {
				// "Clear" empties the screen: what plays and everything queued after it
				screen.getQueue().clear();
				stop(screen);
			}
			case Protocol.ACTION_SKIP -> skip(screen);
			case Protocol.ACTION_LOOP_ON -> setLoop(screen, true);
			case Protocol.ACTION_LOOP_OFF -> setLoop(screen, false);
			case Protocol.ACTION_REMOVE -> {
				if (screen.isGuarded()) {
					// placed by command: taken away by command, so a stray click in the menu can't lose it
					tell(player, "screen-guarded", "name", screen.getName());
				} else if (screen.personal() || player.hasPermission("absolutecinema.admin")) {
					remove(screen);
					tell(player, screen.personal() ? "window-closed" : "screen-removed", "name", screen.getName());
				}
			}
			default -> {
				// unknown action from a newer client
			}
		}
	}

	/** Someone takes over a player's screen whose owner left: it stays, with what it plays, as theirs. */
	private void claim(Player player, CinemaScreen screen) {
		if (!screen.personal() || screen.getGoneAtNanos() == 0 || player.getUniqueId().equals(screen.getOwner())) {
			return;
		}
		if (!player.hasPermission("absolutecinema.window")) {
			tell(player, "no-permission");
			return;
		}
		if (window(player) != null) {
			tell(player, "claim-has-own");
			return;
		}
		// whatever the previous owner was loading must not land on the new owner's screen
		screen.nextTicket();
		if (screen.getStatus() == ScreenStatus.DOWNLOADING || screen.getStatus() == ScreenStatus.CONVERTING) {
			setStatus(screen, ScreenStatus.NONE, 0);
		}
		windows.remove(screen.getOwner(), screen.getId());
		screen.setOwner(player.getUniqueId());
		screen.setOwnerName(player.getName());
		screen.setGoneAtNanos(0);
		screen.setOwnerSeenNanos(now());
		windows.put(player.getUniqueId(), screen.getId());
		votes.forget(screen.getId());
		changed(screen);
		tell(player, "claimed", "name", screen.getName());
	}

	/** A screen made from the menu: the player's own in front of them, or a server one at the block looked at. */
	public void onCreate(Player player, byte kind, float width, float height, float curve, String name, String link) {
		if (!Float.isFinite(width) || !Float.isFinite(height) || !Float.isFinite(curve)) {
			return;
		}
		if (tooSoon(lastCreate, player, 1_000_000_000L)) {
			return;
		}
		if (kind == Protocol.CREATE_OWN) {
			if (!player.hasPermission("absolutecinema.window")) {
				tell(player, "no-permission");
				return;
			}
			CinemaScreen own = createOwn(player, width, height, curve);
			tell(player, "window-created");
			if (!link.isBlank()) {
				Bukkit.getScheduler().runTaskLater(plugin, () -> onPlay(player, own.getId(), false, link), 12L);
			}
			return;
		}
		if (kind != Protocol.CREATE_SERVER || !player.hasPermission("absolutecinema.admin")) {
			tell(player, "no-permission");
			return;
		}
		String clean = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "");
		if (clean.isEmpty()) {
			clean = "screen-" + (fixedScreens().size() + 1);
		}
		if (clean.length() > 32 || byName(clean) != null || clean.equals("here")) {
			tell(player, "screen-exists", "name", clean);
			return;
		}
		Placement placement = Placement.at(player, Math.clamp(width, 0.5F, ScreenInfo.MAX_SIZE), height);
		if (placement == null) {
			tell(player, "no-target-block");
			return;
		}
		float w = Math.clamp(width, 0.5F, ScreenInfo.MAX_SIZE);
		float h = Math.clamp(height, 0.25F, ScreenInfo.MAX_SIZE);
		CinemaScreen created = createFixed(clean, placement.center(), placement.yaw(), 0F, w, h, curve);
		tell(player, "screen-created", "name", clean, "width", String.format(Locale.ROOT, "%.1f", w),
				"height", String.format(Locale.ROOT, "%.1f", h));
		if (!link.isBlank()) {
			// the player learns about the screen only on the next look-around: wait a moment before playing
			Bukkit.getScheduler().runTaskLater(plugin, () -> onPlay(player, created.getId(), false, link), 12L);
		}
	}

	/** A link pasted into the menu. Imports cost the server bandwidth and disk, so players wait between them. */
	public void onPlay(Player player, UUID screenId, boolean queue, String input) {
		CinemaScreen screen = controlled(screens.get(screenId));
		if (screen == null || !knows(player, screen)) {
			return;
		}
		if (!mayControl(player, screen)) {
			if (MediaSource.parse(input, importer.settings().directLinks()) == null) {
				tell(player, "source-invalid");
				return;
			}
			if (tooSoon(lastProposal, player, settings.importCooldownNanos())) {
				tell(player, "cooldown", "seconds", String.valueOf(settings.importCooldownNanos() / 1_000_000_000L));
				return;
			}
			votes.propose(player, screen, new VoteManager.Proposal(VoteManager.Proposal.PLAY, 0, input, queue));
			return;
		}
		if (!queue && screen.getMedia() != null && sharedVote(player, screen)) {
			if (MediaImporter.isPlaylist(input)) {
				// a whole list "now" would push everyone's picks aside: it waits its turn like any other
				queue = true;
			} else {
				if (MediaSource.parse(input, importer.settings().directLinks()) == null) {
					tell(player, "source-invalid");
					return;
				}
				if (tooSoon(lastProposal, player, settings.importCooldownNanos())) {
					tell(player, "cooldown", "seconds", String.valueOf(settings.importCooldownNanos() / 1_000_000_000L));
					return;
				}
				votes.propose(player, screen, new VoteManager.Proposal(VoteManager.Proposal.PLAY, 0, input, false));
				return;
			}
		}
		boolean admin = player.hasPermission("absolutecinema.admin");
		long now = now();
		Long last = lastImport.get(player.getUniqueId());
		if (!admin && last != null && now - last < settings.importCooldownNanos()) {
			tell(player, "cooldown", "seconds",
					String.valueOf((settings.importCooldownNanos() - (now - last)) / 1_000_000_000L + 1));
			return;
		}
		if (MediaImporter.isPlaylist(input)) {
			lastImport.put(player.getUniqueId(), now);
			tell(player, "playlist-loading");
			// playing it now replaces whatever loads: a later choice (or another owner's) must win over this one
			boolean playNow = !queue || screen.getMedia() == null;
			long ticket = playNow ? screen.nextTicket() : screen.getLoadTicket();
			importer.playlist(input.strip(), 100).whenComplete((found, error) -> Bukkit.getScheduler().runTask(plugin,
					() -> {
						if (!screens.containsKey(screen.getId()) || !player.isOnline() || !mayControl(player, screen)
								|| playNow && screen.getLoadTicket() != ticket) {
							return;
						}
						if (error != null) {
							Throwable cause = error.getCause() != null ? error.getCause() : error;
							tell(player, "failed", "reason", cause.getMessage() == null ? "?" : cause.getMessage());
							return;
						}
						int allowance = queueAllowance(player, screen);
						if (allowance <= 0) {
							tell(player, "queue-own-limit", "count",
									String.valueOf(plugin.getConfig().getInt("votes.queue-per-player", 15)));
							return;
						}
						List<String> take = found.subList(0, Math.min(Math.min(found.size(), allowance),
								Math.max(0, 100 - screen.getQueue().size())));
						if (playNow) {
							// play now: the playlist goes in front of what was queued, and its first video starts
							for (int i = take.size() - 1; i >= 0; i--) {
								screen.getQueue().addFirst(take.get(i));
							}
							take.forEach(link -> screen.addOwner(link, player.getUniqueId()));
							skip(screen);
						} else {
							screen.getQueue().addAll(take);
							take.forEach(link -> screen.addOwner(link, player.getUniqueId()));
						}
						save(screen);
						tell(player, "playlist-queued", "count", String.valueOf(take.size()), "name", screen.getName());
					}));
			return;
		}
		boolean links = importer.settings().directLinks()
				&& (!screen.personal() || player.hasPermission("absolutecinema.window.links"));
		MediaSource source = MediaSource.parse(input, links);
		if (source == null) {
			tell(player, "source-invalid");
			return;
		}
		if (queue && screen.getMedia() != null && queueAllowance(player, screen) <= 0) {
			tell(player, "queue-own-limit", "count",
					String.valueOf(plugin.getConfig().getInt("votes.queue-per-player", 15)));
			return;
		}
		lastImport.put(player.getUniqueId(), now);
		if (queue && screen.getMedia() != null) {
			if (enqueue(screen, input, player.getUniqueId())) {
				tell(player, "queued", "name", screen.getName(), "position", String.valueOf(screen.getQueue().size()));
			} else {
				tell(player, "queue-full");
			}
			return;
		}
		if (!admin && !importing.add(player.getUniqueId())) {
			tell(player, "import-busy");
			return;
		}
		tell(player, "loading", "source", source.kind().label());
		play(screen, source, (entry, error) -> {
			importing.remove(player.getUniqueId());
			if (error != null) {
				tell(player, "failed", "reason", error.getMessage() == null ? "?" : error.getMessage());
			} else {
				tell(player, "ready", "title", entry.title(), "name", screen.getName());
			}
		});
	}

	/** Does what a vote decided. */
	void carryOut(CinemaScreen screen, VoteManager.Proposal proposal, UUID starter) {
		switch (proposal.action()) {
			case Protocol.ACTION_PAUSE -> pause(screen);
			case Protocol.ACTION_RESUME -> resume(screen);
			case Protocol.ACTION_SEEK -> seek(screen, proposal.argument());
			case Protocol.ACTION_SKIP -> skip(screen);
			case Protocol.ACTION_STOP -> {
				screen.getQueue().clear();
				stop(screen);
			}
			case VoteManager.Proposal.PLAY -> {
				MediaSource source = MediaSource.parse(proposal.link(), importer.settings().directLinks());
				if (source == null) {
					return;
				}
				if (proposal.queue() && screen.getMedia() != null) {
					enqueue(screen, proposal.link(), starter);
				} else {
					play(screen, source, null);
				}
			}
			default -> {
				// nothing else is voted on
			}
		}
	}

	CinemaScreen byId(UUID id) {
		return screens.get(id);
	}

	public VoteManager votes() {
		return votes;
	}

	/** Rate limit per player: @return true, and nothing is recorded, if the last time was too recent */
	private static boolean tooSoon(Map<UUID, Long> last, Player player, long gapNanos) {
		long now = now();
		Long previous = last.get(player.getUniqueId());
		if (previous != null && now - previous < gapNanos) {
			return true;
		}
		last.put(player.getUniqueId(), now);
		return false;
	}

	/** What the player's menu may show; with {@code open} the menu opens. */
	public void sendMenu(Player player, boolean open) {
		clients.send(player, Protocol.S_MENU, out -> {
			out.writeBoolean(open);
			out.writeBoolean(player.hasPermission("absolutecinema.admin"));
			out.writeBoolean(player.hasPermission("absolutecinema.control"));
			out.writeBoolean(player.hasPermission("absolutecinema.window"));
			out.writeBoolean(votes.enabled());
		});
	}

	/** The owner went away: the screen stays for {@code windows.leave-grace-minutes}, for a kick or a lag spike. */
	public void onQuit(Player player) {
		known.remove(player.getUniqueId());
		lastImport.remove(player.getUniqueId());
		poseTokens.remove(player.getUniqueId());
		lastCreate.remove(player.getUniqueId());
		lastProposal.remove(player.getUniqueId());
		lastResync.remove(player.getUniqueId());
		importing.remove(player.getUniqueId());
		for (CinemaScreen screen : screens.values()) {
			screen.getViewers().remove(player.getUniqueId());
		}
	}

	/** A client said hello: it knows nothing yet. */
	public void onHello(Player player) {
		known.put(player.getUniqueId(), new HashSet<>());
		clients.send(player, Protocol.S_RESET, out -> {
		});
		sendMenu(player, false);
	}

	void tell(Player player, String key, String... placeholders) {
		if (!player.isOnline()) {
			return;
		}
		net.kyori.adventure.text.Component message = plugin.getLang().getMessage(key, player, placeholders);
		if (message != null) {
			player.sendMessage(message);
		}
	}

	// tick

	/**
	 * Fetching the next queued video ahead, per screen: which item, whether it is underway or done, and when a
	 * failed try may go again. A completion for an item that is no longer next changes nothing.
	 */
	private static final class Preload {
		final String key;
		boolean inFlight;
		boolean done;
		int failures;
		long retryAtNanos;

		Preload(String key) {
			this.key = key;
		}
	}

	private static final int PRELOAD_TRIES = 4;
	private final Map<UUID, Preload> preloaded = new java.util.HashMap<>();

	/** Most of the way through: the server fetches the next queued video now, so it starts without a wait. */
	private void preloadNext(CinemaScreen screen, MediaEntry media, long now) {
		int percent = plugin.getConfig().getInt("screens.preload-next-percent", 70);
		String next = screen.getQueue().peekFirst();
		if (percent <= 0 || percent >= 100 || next == null
				|| screen.positionNanos(now) < media.durationNanos() / 100 * percent) {
			return;
		}
		String key = screen.getGeneration() + "|" + next;
		Preload state = preloaded.get(screen.getId());
		if (state == null || !state.key.equals(key)) {
			state = new Preload(key);
			preloaded.put(screen.getId(), state);
		}
		if (state.inFlight || state.done || state.failures >= PRELOAD_TRIES || now < state.retryAtNanos) {
			return;
		}
		MediaSource source = MediaSource.parse(next, importer.settings().directLinks());
		if (source == null || source.live()) {
			state.done = true;
			return;
		}
		Preload attempt = state;
		attempt.inFlight = true;
		UUID id = screen.getId();
		importer.load(source, null).whenComplete((entry, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
			attempt.inFlight = false;
			if (preloaded.get(id) != attempt) {
				// the queue moved on meanwhile: this result belongs to nobody
				return;
			}
			if (error == null) {
				attempt.done = true;
				// the title is known now: show it in the queue
				CinemaScreen current = screens.get(id);
				if (current != null) {
					queueSent.remove(id);
					syncQueue(current);
				}
			} else {
				attempt.failures++;
				// 30 s, 60 s, 120 s, then it waits for the switch to try again
				attempt.retryAtNanos = now() + (30_000_000_000L << Math.min(attempt.failures - 1, 3));
				logger.debug("Preloading {} failed ({}): {}", next, attempt.failures, error.getMessage());
			}
		}));
	}

	public void tick() {
		ticks++;
		long now = now();
		if (ticks % 20 == 0) {
			votes.tick();
		}
		if (ticks % 10 == 0) {
			for (World world : Bukkit.getWorlds()) {
				refreshKnown(world);
			}
			dropFarWindows();
		}
		for (CinemaScreen screen : List.copyOf(screens.values())) {
			if (!screens.containsKey(screen.getId())) {
				continue;
			}
			switch (screen.getPhase()) {
				case LOADING -> checkReady(screen, now);
				case PLAYING -> checkEnd(screen, now);
				default -> {
					// nothing moves
				}
			}
			if (ticks % settings.viewersIntervalTicks() == 0 && screen.getMedia() != null) {
				broadcastViewers(screen);
			}
		}
		if (ticks % 20 == 0) {
			pinnedSnapshot = Set.copyOf(pinnedMedia());
		}
		if (ticks % 600 == 0) {
			for (CinemaScreen screen : screens.values()) {
				if (screen.getPhase() == Phase.PLAYING) {
					save(screen);
				}
			}
		}
	}

	private void checkReady(CinemaScreen screen, long now) {
		List<Player> audience = audience(screen);
		int ready = 0;
		for (Player player : audience) {
			CinemaScreen.Viewer viewer = screen.getViewers().get(player.getUniqueId());
			if (viewer != null && viewer.ready) {
				ready++;
			}
		}
		if (audience.isEmpty()) {
			// nobody near (right after a restart, everyone walked off): don't play to an empty world, and don't
			// run through the queue fetching videos nobody sees. Start when someone comes.
			screen.setReadyDeadlineNanos(now + settings.readyTimeoutNanos());
			setStatus(screen, ScreenStatus.BUFFERING, 0F);
			return;
		}
		float share = (float) ready / audience.size();
		if (share >= settings.readyShare() || now >= screen.getReadyDeadlineNanos()) {
			start(screen, screen.getTimeline().positionAt(now));
			return;
		}
		setStatus(screen, ScreenStatus.BUFFERING, share);
	}

	private void checkEnd(CinemaScreen screen, long now) {
		MediaEntry media = screen.getMedia();
		if (media == null || screen.isLoop() || media.durationNanos() <= 0) {
			return;
		}
		preloadNext(screen, media, now);
		if (screen.positionNanos(now) >= media.durationNanos()) {
			// ENDED first: the next media loads asynchronously and this must not fire again meanwhile
			screen.setTimeline(Timeline.paused(media.durationNanos(), now, media.durationNanos(), false));
			screen.setPhase(Phase.ENDED);
			broadcastTimeline(screen);
			if (!screen.getQueue().isEmpty()) {
				skip(screen);
			}
			save(screen);
		}
	}

	/**
	 * Where a viewer is now. A report is up to a second old: while the screen plays, it is carried forward by its
	 * age (at most 1.5 s, so a viewer that really stalls still shows), else every report looked a second or two
	 * behind and an in-sync viewer got the "late" mark. A viewer that hasn't said yet stands at the screen's place,
	 * never at how much it has downloaded (that is not a position: it showed in-sync viewers at the start).
	 */
	private static long viewerPosition(CinemaScreen screen, CinemaScreen.Viewer viewer, long now) {
		if (viewer.positionNanos < 0) {
			return Math.max(0, screen.positionNanos(now));
		}
		long age = screen.getPhase() == Phase.PLAYING ? Math.clamp(now - viewer.positionAtNanos, 0, 1_500_000_000L) : 0;
		return viewer.positionNanos + age;
	}

	private void broadcastViewers(CinemaScreen screen) {
		List<Player> audience = audience(screen);
		if (audience.isEmpty()) {
			return;
		}
		long now = now();
		long stale = 5_000_000_000L;
		List<Map.Entry<UUID, CinemaScreen.Viewer>> heard = new ArrayList<>();
		for (Player player : audience) {
			CinemaScreen.Viewer viewer = screen.getViewers().get(player.getUniqueId());
			if (viewer != null && now - viewer.lastHeardNanos < stale) {
				heard.add(Map.entry(player.getUniqueId(), viewer));
			}
		}
		byte[] message = ClientRegistry.encode(Protocol.S_VIEWERS, out -> {
				Wire.writeUuid(out, screen.getId());
				out.writeInt(screen.getGeneration());
				int count = Math.min(heard.size(), 64);
				out.writeInt(count);
				for (int i = 0; i < count; i++) {
					Map.Entry<UUID, CinemaScreen.Viewer> entry = heard.get(i);
					Wire.writeUuid(out, entry.getKey());
					CinemaScreen.Viewer viewer = entry.getValue();
					out.writeLong(viewerPosition(screen, viewer, now));
					out.writeBoolean(viewer.ready);
				}
		});
		for (Player player : audience) {
			clients.sendRaw(player, message);
		}
	}

	// who sees what

	private boolean visibleTo(CinemaScreen screen, Player player) {
		if (!screen.in(player.getWorld())) {
			return false;
		}
		if (screen.personal() && !player.getUniqueId().equals(screen.getOwner()) && !screen.isShared()) {
			return false;
		}
		double reach = settings.viewDistance() + Math.max(screen.getWidth(), screen.getHeight());
		return screen.distanceSquared(player.getLocation()) <= reach * reach;
	}

	private boolean knows(Player player, CinemaScreen screen) {
		Set<UUID> set = known.get(player.getUniqueId());
		return set != null && set.contains(screen.getId());
	}

	private List<Player> knowers(CinemaScreen screen) {
		List<Player> players = new ArrayList<>();
		for (Map.Entry<UUID, Set<UUID>> entry : known.entrySet()) {
			if (entry.getValue().contains(screen.getId())) {
				Player player = Bukkit.getPlayer(entry.getKey());
				if (player != null) {
					players.add(player);
				}
			}
		}
		return players;
	}

	/** Players near enough to hear the screen: whose readiness and position count. */
	List<Player> audience(CinemaScreen screen) {
		List<Player> players = new ArrayList<>();
		// measured from the centre: a big screen is watched from farther away than its hearing radius alone
		double radius = Math.max(16, screen.getHearRadius()) + Math.max(screen.getWidth(), screen.getHeight()) / 2.0;
		for (Player player : knowers(screen)) {
			if (screen.distanceSquared(player.getLocation()) <= radius * radius) {
				players.add(player);
			}
		}
		return players;
	}

	/**
	 * Makes {@code mirror} show what {@code main} shows. What the mirror played stops; it plays nothing itself, its
	 * menu controls the main screen.
	 *
	 * @return false if the two can't be linked: the same screen, a personal one, or another world
	 */
	public boolean link(CinemaScreen mirror, CinemaScreen main) {
		CinemaScreen root = controlled(main);
		if (root == mirror || mirror.personal() || root.personal() || !java.util.Objects.equals(mirror.getWorld(),
				root.getWorld())) {
			return false;
		}
		if (mirror.getMedia() != null) {
			stop(mirror);
		}
		mirror.getQueue().clear();
		// anything that mirrored this screen now mirrors the root, no chains
		for (CinemaScreen other : screens.values()) {
			if (mirror.getId().equals(other.getMirrorOf())) {
				other.setMirrorOf(root.getId());
				changed(other);
			}
		}
		mirror.setMirrorOf(root.getId());
		changed(mirror);
		return true;
	}

	public void setGuarded(CinemaScreen screen, boolean guarded) {
		screen.setGuarded(guarded);
		save(screen);
	}

	public void unlink(CinemaScreen mirror) {
		if (mirror.getMirrorOf() != null) {
			mirror.setMirrorOf(null);
			changed(mirror);
		}
	}

	/** The screen whose media this one shows: itself, or the one it mirrors. */
	public CinemaScreen controlled(CinemaScreen screen) {
		if (screen == null || screen.getMirrorOf() == null) {
			return screen;
		}
		CinemaScreen main = screens.get(screen.getMirrorOf());
		return main == null ? screen : main;
	}

	/** A screen is known to a player who sees it, or who sees a mirror of it: the mirror needs its picture. */
	private boolean visibleWithMirrors(CinemaScreen screen, Player player) {
		if (visibleTo(screen, player)) {
			return true;
		}
		for (CinemaScreen other : screens.values()) {
			if (screen.getId().equals(other.getMirrorOf()) && visibleTo(other, player)) {
				return true;
			}
		}
		return false;
	}

	private void refreshKnown(World world) {
		for (Player player : world.getPlayers()) {
			Set<UUID> set = known.get(player.getUniqueId());
			if (set == null || !clients.hasMod(player)) {
				continue;
			}
			for (CinemaScreen screen : screens.values()) {
				boolean visible = visibleWithMirrors(screen, player);
				if (visible && set.add(screen.getId())) {
					sendEverything(player, screen);
				} else if (!visible && set.remove(screen.getId())) {
					clients.send(player, Protocol.S_SCREEN_REMOVE, out -> Wire.writeUuid(out, screen.getId()));
					screen.getViewers().remove(player.getUniqueId());
				}
			}
		}
	}

	private void dropFarWindows() {
		for (Map.Entry<UUID, UUID> entry : List.copyOf(windows.entrySet())) {
			Player owner = Bukkit.getPlayer(entry.getKey());
			CinemaScreen window = screens.get(entry.getValue());
			if (window == null) {
				windows.remove(entry.getKey());
				continue;
			}
			double max = settings.windowMaxDistance() * 2.0;
			boolean near = owner != null && window.in(owner.getWorld())
					&& window.distanceSquared(owner.getLocation()) <= max * max;
			long now = now();
			if (near) {
				window.setOwnerSeenNanos(now);
				if (window.getGoneAtNanos() != 0) {
					// back in time: the countdown goes
					window.setGoneAtNanos(0);
					changed(window);
				}
			} else if (window.getGoneAtNanos() == 0 && settings.windowGraceNanos() > 0
					&& now - window.getOwnerSeenNanos() > 2_000_000_000L) {
				// gone for a moment, not just a hiccup: show everyone when the screen goes
				window.setGoneAtNanos(window.getOwnerSeenNanos() + settings.windowGraceNanos());
				changed(window);
			}
			if (!near && now - window.getOwnerSeenNanos() > settings.windowGraceNanos()) {
				// gone, kicked, or far away for longer than the grace period
				remove(window);
			}
		}
	}

	private void sendEverything(Player player, CinemaScreen screen) {
		clients.sendRaw(player, screenMessage(screen));
		clients.sendRaw(player, queueMessage(screen));
		if (screen.getMedia() != null) {
			clients.sendRaw(player, mediaMessage(screen));
			clients.sendRaw(player, timelineMessage(screen));
		}
		clients.sendRaw(player, statusMessage(screen));
	}

	// each message is encoded once and the same bytes go to every viewer

	private static byte[] screenMessage(CinemaScreen screen) {
		ScreenInfo info = screen.info();
		return ClientRegistry.encode(Protocol.S_SCREEN, info::write);
	}

	private static byte[] mediaMessage(CinemaScreen screen) {
		MediaEntry media = screen.getMedia();
		return ClientRegistry.encode(Protocol.S_MEDIA, out -> {
			Wire.writeUuid(out, screen.getId());
			out.writeInt(screen.getGeneration());
			media.info().write(out);
		});
	}

	private static byte[] timelineMessage(CinemaScreen screen) {
		return ClientRegistry.encode(Protocol.S_TIMELINE, out -> {
			Wire.writeUuid(out, screen.getId());
			out.writeInt(screen.getGeneration());
			out.writeByte(screen.getPhase().ordinal());
			screen.getTimeline().write(out);
		});
	}

	private static byte[] statusMessage(CinemaScreen screen) {
		return ClientRegistry.encode(Protocol.S_STATUS, out -> {
			Wire.writeUuid(out, screen.getId());
			out.writeByte(screen.getStatus().ordinal());
			out.writeFloat(screen.getStatusProgress());
		});
	}

	/** What each screen's players were last told is queued, to tell them only of changes. */
	private final Map<UUID, List<String>> queueSent = new java.util.HashMap<>();
	/** Goes up with every change of a screen's queue; edits name the revision they were made on. */
	private final Map<UUID, Integer> queueRevision = new java.util.HashMap<>();
	/** Room for the labels in one message, well under {@link Protocol#MAX_SERVER_MESSAGE}. */
	private static final int QUEUE_MESSAGE_BYTES = 24 * 1024;
	private static final int QUEUE_LABEL_CHARS = 100;

	private void syncQueue(CinemaScreen screen) {
		List<String> now = List.copyOf(screen.getQueue());
		if (!now.equals(queueSent.get(screen.getId()))) {
			queueSent.put(screen.getId(), now);
			queueRevision.merge(screen.getId(), 1, Integer::sum);
			broadcast(screen, queueMessage(screen));
		}
	}

	private byte[] queueMessage(CinemaScreen screen) {
		List<String> items = List.copyOf(screen.getQueue());
		int revision = queueRevision.getOrDefault(screen.getId(), 0);
		List<String> labels = new ArrayList<>();
		int bytes = 0;
		for (String item : items) {
			String label = queueLabel(item);
			// modified UTF-8: up to three bytes a character, two for the length
			int size = 2 + label.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + label.length();
			if (bytes + size > QUEUE_MESSAGE_BYTES) {
				break;
			}
			bytes += size;
			labels.add(label);
		}
		return ClientRegistry.encode(Protocol.S_QUEUE, out -> {
			Wire.writeUuid(out, screen.getId());
			out.writeInt(revision);
			out.writeInt(items.size());
			out.writeInt(labels.size());
			for (String label : labels) {
				Wire.writeString(out, label);
			}
		});
	}

	/** A queued link as players see it: the title once the server has the video, else the link, shortened. */
	private String queueLabel(String input) {
		String label = input.strip().replaceFirst("^https?://(www\\.)?", "");
		MediaSource source = MediaSource.parse(input, true);
		if (source != null) {
			MediaEntry entry = importer.library().find(source.key());
			String listed = importer.playlistTitle(input);
			if (entry != null && !entry.title().isBlank()) {
				label = entry.artist().isBlank() ? entry.title() : entry.title() + " — " + entry.artist();
			} else if (listed != null) {
				label = listed;
			}
		}
		return label.length() > QUEUE_LABEL_CHARS ? label.substring(0, QUEUE_LABEL_CHARS) + "…" : label;
	}

	/**
	 * A player moves or removes something queued on a screen they control. Only on the revision they saw: if the
	 * queue changed since (playback moved on, someone else edited it), nothing happens and they get the list again.
	 */
	/** A client lost something of a screen it knows: send it all again, at most every few seconds. */
	public void onResync(Player player, UUID screenId) {
		CinemaScreen screen = screens.get(screenId);
		if (screen == null || !knows(player, screen) || tooSoon(lastResync, player, 3_000_000_000L)) {
			return;
		}
		sendEverything(player, screen);
	}

	private final Map<UUID, Long> lastResync = new java.util.HashMap<>();

	public void onQueue(Player player, UUID screenId, int revision, byte op, int index, int to) {
		CinemaScreen screen = controlled(screens.get(screenId));
		if (screen == null || !knows(player, screen) || !mayControl(player, screen)) {
			return;
		}
		syncQueue(screen);
		List<String> items = new ArrayList<>(screen.getQueue());
		boolean valid = revision == queueRevision.getOrDefault(screen.getId(), 0) && index >= 0
				&& index < items.size() && (op == Protocol.QUEUE_REMOVE
				|| op == Protocol.QUEUE_MOVE && to >= 0 && to < items.size() && to != index);
		if (!valid) {
			clients.sendRaw(player, queueMessage(screen));
			return;
		}
		if (sharedVote(player, screen)) {
			// others watch: only your own items may go, and nobody jumps the queue (fair order); admins may
			boolean own = screen.queuedBy(items.get(index)).contains(player.getUniqueId());
			if (op != Protocol.QUEUE_REMOVE || !own) {
				tell(player, op == Protocol.QUEUE_REMOVE ? "queue-not-yours" : "queue-no-reorder");
				clients.sendRaw(player, queueMessage(screen));
				return;
			}
		}
		if (op == Protocol.QUEUE_REMOVE) {
			screen.dropOwner(items.get(index), player.getUniqueId());
			items.remove(index);
		} else {
			items.add(to, items.remove(index));
		}
		screen.getQueue().clear();
		screen.getQueue().addAll(items);
		save(screen);
	}

	private void broadcast(CinemaScreen screen, byte[] message) {
		for (Player player : knowers(screen)) {
			clients.sendRaw(player, message);
		}
	}

	private void broadcastTimeline(CinemaScreen screen) {
		broadcast(screen, timelineMessage(screen));
	}

	private void broadcastStatus(CinemaScreen screen) {
		broadcast(screen, statusMessage(screen));
	}


	/** Names for tab completion, lower case. */
	public List<String> names() {
		List<String> names = new ArrayList<>();
		for (CinemaScreen screen : fixedScreens()) {
			names.add(screen.getName().toLowerCase(Locale.ROOT));
		}
		return names;
	}
}
