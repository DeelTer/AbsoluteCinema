package ru.deelter.absolutecinema.plugin.screen;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import ru.deelter.absolutecinema.plugin.CinemaPlugin;
import ru.deelter.absolutecinema.sync.Protocol;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Lets players change a server screen together, so one passer-by can't stop a film for everyone: players without
 * rights for anything, and (with {@code votes.shared-screens}) everyone but admins for skipping, clearing and
 * playing at once while others watch. A request starts a vote among those who hear the screen; it passes when more
 * than {@code votes.share} of them say yes within {@code votes.seconds}, and fails as soon as the no votes make that
 * impossible. One vote per screen at a time; asking for the same thing counts as a yes.
 */
public final class VoteManager {

	/** What is voted on: a control action, or a link to open ({@code action == PLAY}). */
	public record Proposal(byte action, long argument, String link, boolean queue) {
		public static final byte PLAY = 100;

		String key() {
			return switch (action) {
				case Protocol.ACTION_PAUSE -> "vote-action-pause";
				case Protocol.ACTION_RESUME -> "vote-action-resume";
				case Protocol.ACTION_SEEK -> "vote-action-seek";
				case Protocol.ACTION_SKIP -> "vote-action-skip";
				case Protocol.ACTION_STOP -> "vote-action-clear";
				default -> queue ? "vote-action-queue" : "vote-action-play";
			};
		}

		boolean same(Proposal other) {
			return action == other.action && queue == other.queue && java.util.Objects.equals(link, other.link)
					&& (action != Protocol.ACTION_SEEK || Math.abs(argument - other.argument) < 10_000_000_000L);
		}
	}

	private static final class Vote {
		final Proposal proposal;
		final UUID starter;
		/** What played when it started: "next" or "pause" must not hit something that came on since. */
		final int generation;
		final Set<UUID> yes = new HashSet<>();
		final Set<UUID> no = new HashSet<>();
		final long deadline;

		Vote(Proposal proposal, UUID starter, int generation, long deadline) {
			this.proposal = proposal;
			this.starter = starter;
			this.generation = generation;
			this.deadline = deadline;
		}
	}

	/** Who started a vote that failed, per screen, until when they may start another there: no chat flood. */
	private final Map<UUID, Map<UUID, Long>> refused = new HashMap<>();

	private final CinemaPlugin plugin;
	private final ScreenManager screens;
	private final Map<UUID, Vote> votes = new HashMap<>();

	VoteManager(CinemaPlugin plugin, ScreenManager screens) {
		this.plugin = plugin;
		this.screens = screens;
	}

	public boolean enabled() {
		return plugin.getConfig().getBoolean("votes.enabled", true);
	}

	private double share() {
		return Math.clamp(plugin.getConfig().getDouble("votes.share", 0.5), 0.01, 1.0);
	}

	private long seconds() {
		return Math.clamp(plugin.getConfig().getLong("votes.seconds", 30), 5, 600);
	}

	/** A player without rights asks for something: start a vote, or count them in the running one. */
	void propose(Player player, CinemaScreen screen, Proposal proposal) {
		if (screen.isLocked()) {
			screens.tell(player, "screen-locked");
			return;
		}
		if (!enabled() || screen.personal()) {
			screens.tell(player, "no-permission");
			return;
		}
		List<Player> audience = screens.audience(screen);
		if (!audience.contains(player)) {
			screens.tell(player, "vote-too-far");
			return;
		}
		Vote running = votes.get(screen.getId());
		if (running != null) {
			if (running.proposal.same(proposal)) {
				cast(player, screen, running, true);
			} else {
				screens.tell(player, "vote-busy");
			}
			return;
		}
		long now = ScreenManager.now();
		Long until = refused.getOrDefault(screen.getId(), Map.of()).get(player.getUniqueId());
		if (until != null && now < until) {
			screens.tell(player, "vote-wait", "seconds", String.valueOf((until - now) / 1_000_000_000L + 1));
			return;
		}
		Vote vote = new Vote(proposal, player.getUniqueId(), screen.getGeneration(),
				now + seconds() * 1_000_000_000L);
		votes.put(screen.getId(), vote);
		vote.yes.add(player.getUniqueId());
		if (!check(screen, vote)) {
			announce(screen, player, vote, audience);
		}
	}

	/** {@code /cinema vote [yes|no]}: a say in the vote at the screen the player hears. */
	public void vote(Player player, boolean yes) {
		for (Map.Entry<UUID, Vote> entry : List.copyOf(votes.entrySet())) {
			CinemaScreen screen = screens.byId(entry.getKey());
			if (screen != null && screens.audience(screen).contains(player)) {
				cast(player, screen, entry.getValue(), yes);
				return;
			}
		}
		screens.tell(player, "vote-none");
	}

	private void cast(Player player, CinemaScreen screen, Vote vote, boolean yes) {
		UUID id = player.getUniqueId();
		boolean changed = yes ? vote.yes.add(id) : vote.no.add(id);
		(yes ? vote.no : vote.yes).remove(id);
		if (changed) {
			screens.tell(player, yes ? "vote-counted" : "vote-counted-no", "yes", String.valueOf(vote.yes.size()),
					"need", String.valueOf(needed(screen)));
		}
		check(screen, vote);
	}

	/** More than the share: with two watching, both must agree, so one of them alone never decides for the other. */
	private int needed(CinemaScreen screen) {
		int audience = screens.audience(screen).size();
		return Math.clamp((int) Math.floor(audience * share()) + 1, 1, Math.max(1, audience));
	}

	/** @return whether the vote is decided: passed and carried out, or lost for good */
	private boolean check(CinemaScreen screen, Vote vote) {
		Set<UUID> present = new HashSet<>();
		for (Player player : screens.audience(screen)) {
			present.add(player.getUniqueId());
		}
		vote.yes.retainAll(present);
		vote.no.retainAll(present);
		int needed = needed(screen);
		boolean stale = vote.generation != screen.getGeneration()
				&& vote.proposal.action() != Proposal.PLAY && vote.proposal.action() != Protocol.ACTION_STOP;
		if (stale || vote.no.size() > present.size() - needed) {
			fail(screen, vote);
			return true;
		}
		if (vote.yes.size() < needed) {
			return false;
		}
		votes.remove(screen.getId());
		for (Player player : screens.audience(screen)) {
			screens.tell(player, "vote-passed", "action", plugin.getLang().getRaw(vote.proposal.key(), player));
		}
		screens.carryOut(screen, vote.proposal, vote.starter);
		return true;
	}

	private void fail(CinemaScreen screen, Vote vote) {
		votes.remove(screen.getId());
		// twice the voting time before the same player may ask again at this screen
		long until = ScreenManager.now() + 2 * seconds() * 1_000_000_000L;
		Map<UUID, Long> byScreen = refused.computeIfAbsent(screen.getId(), id -> new HashMap<>());
		byScreen.values().removeIf(time -> time < ScreenManager.now());
		byScreen.put(vote.starter, until);
		for (Player player : screens.audience(screen)) {
			screens.tell(player, "vote-failed");
		}
	}

	private void announce(CinemaScreen screen, Player starter, Vote vote, List<Player> audience) {
		TagResolver yes = Placeholder.styling("yes", ClickEvent.runCommand("/cinema vote yes"));
		TagResolver no = Placeholder.styling("no", ClickEvent.runCommand("/cinema vote no"));
		for (Player player : audience) {
			// a new key: a server's older lang file still has "vote-started" without the "No" button
			Component message = plugin.getLang().getMessage("vote-open", player, yes, no,
					Placeholder.unparsed("player", starter.getName()),
					Placeholder.unparsed("action", plugin.getLang().getRaw(vote.proposal.key(), player)),
					Placeholder.unparsed("need", String.valueOf(needed(screen))),
					Placeholder.unparsed("seconds", String.valueOf(seconds())));
			if (message != null) {
				player.sendMessage(message);
			}
		}
	}

	void tick() {
		long now = ScreenManager.now();
		for (Map.Entry<UUID, Vote> entry : List.copyOf(votes.entrySet())) {
			CinemaScreen screen = screens.byId(entry.getKey());
			if (screen == null) {
				votes.remove(entry.getKey());
				continue;
			}
			if (check(screen, entry.getValue())) {
				continue;
			}
			if (now > entry.getValue().deadline) {
				fail(screen, entry.getValue());
			}
		}
	}

	void forget(UUID screen) {
		votes.remove(screen);
		refused.remove(screen);
	}

	static List<Player> online(Set<UUID> ids) {
		return ids.stream().map(Bukkit::getPlayer).filter(java.util.Objects::nonNull).toList();
	}
}
