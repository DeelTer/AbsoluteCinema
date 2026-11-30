package ru.deelter.absolutecinema.plugin.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import org.bukkit.entity.Player;
import ru.deelter.absolutecinema.plugin.CinemaPlugin;
import ru.deelter.absolutecinema.plugin.relay.MediaSource;
import ru.deelter.absolutecinema.plugin.screen.CinemaScreen;
import ru.deelter.absolutecinema.plugin.screen.TimeFormat;

/**
 * {@code /window}: a player's own screen that floats in front of them. It exists while they are online and near
 * it; they move and resize it with the mod (grab key, then mouse and wheel).
 */
public final class WindowCommand {

	private static final String USE = "absolutecinema.window";
	private static final String SHARE = "absolutecinema.window.share";

	private final CinemaPlugin plugin;
	private final Feedback feedback;

	public WindowCommand(CinemaPlugin plugin) {
		this.plugin = plugin;
		this.feedback = new Feedback(plugin);
	}

	public LiteralCommandNode<CommandSourceStack> build() {
		return Commands.literal("window")
				.requires(s -> s.getExecutor() instanceof Player && s.getSender().hasPermission(USE))
				.then(Commands.literal("open").then(Arguments.source(plugin).executes(this::open)))
				.then(Commands.literal("close").executes(this::close))
				.then(Commands.literal("share").requires(s -> s.getSender().hasPermission(SHARE))
						.then(Commands.argument("enabled", BoolArgumentType.bool()).executes(this::share)))
				.then(Commands.literal("pause").executes(c -> control(c, "pause")))
				.then(Commands.literal("resume").executes(c -> control(c, "resume")))
				.then(Commands.literal("seek").then(Arguments.time().executes(this::seek)))
				.build();
	}

	private int open(CommandContext<CommandSourceStack> context) {
		Player player = (Player) context.getSource().getExecutor();
		if (plugin.getImporter() == null) {
			feedback.send(player, "relay-disabled");
			return 0;
		}
		if (!plugin.getClients().hasMod(player)) {
			feedback.send(player, "window-needs-mod");
			return 0;
		}
		MediaSource source = MediaSource.parse(StringArgumentType.getString(context, "source"),
				plugin.getImporter().settings().directLinks() && player.hasPermission("absolutecinema.window.links"));
		if (source == null) {
			feedback.send(player, "source-invalid");
			return 0;
		}
		String input = StringArgumentType.getString(context, "source");
		var existing = plugin.getScreens().window(player);
		boolean fresh = existing == null;
		// through the same checks as the menu: cooldown, one import at a time, permissions
		if (fresh) {
			var created = plugin.getScreens().createOwn(player, 1.6F, 0.9F, 0F);
			org.bukkit.Bukkit.getScheduler().runTaskLater(plugin,
					() -> plugin.getScreens().onPlay(player, created.getId(), false, input), 12L);
		} else {
			plugin.getScreens().onPlay(player, existing.getId(), false, input);
		}
		if (fresh) {
			feedback.send(player, "window-hint");
		}
		return Command.SINGLE_SUCCESS;
	}

	private int close(CommandContext<CommandSourceStack> context) {
		Player player = (Player) context.getSource().getExecutor();
		if (plugin.getScreens().window(player) == null) {
			feedback.send(player, "window-none");
			return 0;
		}
		plugin.getScreens().closeWindow(player);
		feedback.send(player, "window-closed");
		return Command.SINGLE_SUCCESS;
	}

	private int share(CommandContext<CommandSourceStack> context) {
		Player player = (Player) context.getSource().getExecutor();
		boolean enabled = BoolArgumentType.getBool(context, "enabled");
		if (plugin.getScreens().window(player) == null) {
			feedback.send(player, "window-none");
			return 0;
		}
		if (!plugin.getScreens().shareWindow(player, enabled)) {
			feedback.send(player, "window-sharing-disabled");
			return 0;
		}
		feedback.send(player, enabled ? "window-shared" : "window-private");
		return Command.SINGLE_SUCCESS;
	}

	private int control(CommandContext<CommandSourceStack> context, String action) {
		Player player = (Player) context.getSource().getExecutor();
		CinemaScreen window = plugin.getScreens().window(player);
		if (window == null) {
			feedback.send(player, "window-none");
			return 0;
		}
		if (action.equals("pause")) {
			plugin.getScreens().pause(window);
		} else {
			plugin.getScreens().resume(window);
		}
		return Command.SINGLE_SUCCESS;
	}

	private int seek(CommandContext<CommandSourceStack> context) {
		Player player = (Player) context.getSource().getExecutor();
		CinemaScreen window = plugin.getScreens().window(player);
		if (window == null) {
			feedback.send(player, "window-none");
			return 0;
		}
		long time = TimeFormat.parse(StringArgumentType.getString(context, "time"));
		if (time < 0) {
			feedback.send(player, "time-invalid");
			return 0;
		}
		plugin.getScreens().seek(window, time);
		return Command.SINGLE_SUCCESS;
	}
}
