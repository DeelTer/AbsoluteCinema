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
 * Lets players without rights change a server screen together, so one passer-by can't stop a film for everyone.
 * A request starts a vote among those who hear the screen; it passes when {@code votes.share} of them agree
 * within {@code votes.seconds}. One vote per screen at a time; asking for the same thing counts as a yes.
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
		final Set<UUID> yes = new HashSet<>();
		final long deadline;

		Vote(Proposal proposal, long deadline) {
			this.proposal = proposal;
			this.deadline = deadline;
		}
	}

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
				cast(player, screen, running);
			} else {
				screens.tell(player, "vote-busy");
			}
			return;
		}
		Vote vote = new Vote(proposal, ScreenManager.now() + seconds() * 1_000_000_000L);
		votes.put(screen.getId(), vote);
		vote.yes.add(player.getUniqueId());
		if (!check(screen, vote)) {
			announce(screen, player, vote, audience);
		}
	}

	/** {@code /cinema vote}: yes to the vote at the screen the player hears. */
	public void voteYes(Player player) {
		for (Map.Entry<UUID, Vote> entry : List.copyOf(votes.entrySet())) {
			CinemaScreen screen = screens.byId(entry.getKey());
			if (screen != null && screens.audience(screen).contains(player)) {
				cast(player, screen, entry.getValue());
				return;
			}
		}
		screens.tell(player, "vote-none");
	}

	private void cast(Player player, CinemaScreen screen, Vote vote) {
		if (vote.yes.add(player.getUniqueId())) {
			screens.tell(player, "vote-counted", "yes", String.valueOf(vote.yes.size()),
					"need", String.valueOf(needed(screen)));
		}
		check(screen, vote);
	}

	private int needed(CinemaScreen screen) {
		return Math.max(1, (int) Math.ceil(screens.audience(screen).size() * share()));
	}

	/** @return whether the vote passed and was carried out */
	private boolean check(CinemaScreen screen, Vote vote) {
		Set<UUID> present = new HashSet<>();
		for (Player player : screens.audience(screen)) {
			present.add(player.getUniqueId());
		}
		vote.yes.retainAll(present);
		if (vote.yes.size() < needed(screen)) {
			return false;
		}
		votes.remove(screen.getId());
		for (Player player : screens.audience(screen)) {
			screens.tell(player, "vote-passed", "action", plugin.getLang().getRaw(vote.proposal.key(), player));
		}
		screens.carryOut(screen, vote.proposal);
		return true;
	}

	private void announce(CinemaScreen screen, Player starter, Vote vote, List<Player> audience) {
		TagResolver yes = Placeholder.styling("yes", ClickEvent.runCommand("/cinema vote"));
		for (Player player : audience) {
			Component message = plugin.getLang().getMessage("vote-started", player, yes,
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
				votes.remove(entry.getKey());
				for (Player player : screens.audience(screen)) {
					screens.tell(player, "vote-failed");
				}
			}
		}
	}

	void forget(UUID screen) {
		votes.remove(screen);
	}

	static List<Player> online(Set<UUID> ids) {
		return ids.stream().map(Bukkit::getPlayer).filter(java.util.Objects::nonNull).toList();
	}
}
