package ru.deelter.absolutecinema.plugin.screen;

import lombok.Getter;
import lombok.Setter;
import org.bukkit.Location;
import org.bukkit.World;
import ru.deelter.absolutecinema.plugin.relay.MediaEntry;
import ru.deelter.absolutecinema.sync.Phase;
import ru.deelter.absolutecinema.sync.ScreenInfo;
import ru.deelter.absolutecinema.sync.ScreenStatus;
import ru.deelter.absolutecinema.sync.Timeline;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** One screen on the server. Touched on the main thread only. */
@Getter
@Setter
public final class CinemaScreen {

	/** What a viewer said about the current media. */
	public static final class Viewer {
		long bufferedNanos;
		boolean ready;
		long positionNanos = -1;
		/** When {@link #positionNanos} was heard. */
		long positionAtNanos;
		long lastHeardNanos;
	}

	private final UUID id;
	private final String name;
	private UUID owner;
	private String world;
	private double x;
	private double y;
	private double z;
	private float yaw;
	private float pitch;
	private float width;
	private float height;
	private float curve;
	/** Name of the owner, shown over a player's screen. */
	private String ownerName = "";
	/** Last time the owner was online and near: a player's screen outlives a kick or a short walk away. */
	private long ownerSeenNanos = System.nanoTime();
	private float volume = 1F;
	private int hearRadius = 32;
	/** A personal window others may see. */
	private boolean shared;
	private boolean loop;
	/** Only admins may change what it plays: no votes, no player controls. */
	private boolean locked;
	/** The screen this one mirrors, {@code null} if it plays on its own. */
	private UUID mirrorOf;
	/** Made with /cinema screen create: removed only by that command's twin, never from the menu. */
	private boolean guarded;
	/** Server clock time at which this player's screen goes away, its owner gone; 0 while they are here. */
	private long goneAtNanos;
	/** Finished items go back to the end of the queue: a playlist that never ends. */
	private boolean repeatQueue;

	private MediaEntry media;
	private int generation;
	private Phase phase = Phase.IDLE;
	private Timeline timeline = Timeline.paused(0, 0, 0, false);
	private ScreenStatus status = ScreenStatus.NONE;
	private float statusProgress;
	/** Server time at which playback starts even if not every viewer is ready. */
	private long readyDeadlineNanos;
	/** What is being loaded, to drop a load that finishes after something else was asked for. */
	private long loadTicket;
	private final Deque<String> queue = new ArrayDeque<>();
	/**
	 * Who queued each link, oldest first, while the server runs (a restart forgets: those items are nobody's).
	 * May hold more than the queue does: {@link #queuedBy(String)} trims it to what is still queued.
	 */
	private final java.util.Map<String, java.util.List<UUID>> owners = new java.util.HashMap<>();
	private final Map<UUID, Viewer> viewers = new HashMap<>();
	/** Position the screen was saved at, to resume after a restart. */
	private long resumeNanos;

	public CinemaScreen(UUID id, String name, UUID owner) {
		this.id = id;
		this.name = name;
		this.owner = owner;
	}

	public boolean personal() {
		return owner != null;
	}

	public ScreenInfo info() {
		return new ScreenInfo(id, name, x, y, z, yaw, pitch, width, height, curve, volume, hearRadius, owner,
				ownerName == null ? "" : ownerName, locked, mirrorOf, goneAtNanos);
	}

	public void place(Location center, float yaw, float pitch) {
		this.world = center.getWorld().getName();
		this.x = center.getX();
		this.y = center.getY();
		this.z = center.getZ();
		this.yaw = yaw;
		this.pitch = pitch;
	}

	public boolean in(World other) {
		return other.getName().equals(world);
	}

	public double distanceSquared(Location location) {
		double dx = location.getX() - x;
		double dy = location.getY() - y;
		double dz = location.getZ() - z;
		return dx * dx + dy * dy + dz * dz;
	}

	public Location location(World world) {
		return new Location(world, x, y, z);
	}

	public long positionNanos(long now) {
		return timeline.positionAt(now);
	}

	void addOwner(String link, UUID player) {
		if (player != null) {
			owners.computeIfAbsent(link, k -> new java.util.ArrayList<>()).add(player);
		}
	}

	/** Who queued the copies of a link still in the queue: played ones went first, so the oldest names go. */
	java.util.List<UUID> queuedBy(String link) {
		java.util.List<UUID> list = owners.get(link);
		if (list == null) {
			return java.util.List.of();
		}
		long copies = queue.stream().filter(link::equals).count();
		while (list.size() > copies) {
			list.removeFirst();
		}
		if (list.isEmpty()) {
			owners.remove(link);
		}
		return list;
	}

	/** How many queued items this player put there. */
	int queuedBy(UUID player) {
		int count = 0;
		for (String link : java.util.List.copyOf(owners.keySet())) {
			for (UUID owner : queuedBy(link)) {
				if (owner.equals(player)) {
					count++;
				}
			}
		}
		return count;
	}

	/** A copy of the link was taken out by this player (theirs if they had one). */
	void dropOwner(String link, UUID player) {
		java.util.List<UUID> list = owners.get(link);
		if (list != null && !list.remove(player) && !list.isEmpty()) {
			list.removeFirst();
		}
	}

	Viewer viewer(UUID player) {
		return viewers.computeIfAbsent(player, ignored -> new Viewer());
	}

	long nextTicket() {
		return ++loadTicket;
	}
}
