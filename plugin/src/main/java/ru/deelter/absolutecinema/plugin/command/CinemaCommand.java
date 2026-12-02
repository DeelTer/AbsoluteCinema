package ru.deelter.absolutecinema.plugin.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ru.deelter.absolutecinema.plugin.CinemaPlugin;
import ru.deelter.absolutecinema.plugin.relay.MediaSource;
import ru.deelter.absolutecinema.plugin.screen.CinemaScreen;
import ru.deelter.absolutecinema.plugin.screen.Placement;
import ru.deelter.absolutecinema.plugin.screen.ScreenManager;
import ru.deelter.absolutecinema.plugin.screen.TimeFormat;
import ru.deelter.absolutecinema.plugin.tools.Tool;
import ru.deelter.absolutecinema.plugin.tools.ToolManager;

import java.util.Locale;

/**
 * {@code /cinema}: screens, playback and the server's tools. Playback commands take a screen name or
 * {@code here} for the nearest screen.
 */
public final class CinemaCommand {

	private static final String ADMIN = "absolutecinema.admin";
	private static final String CONTROL = "absolutecinema.control";

	private final CinemaPlugin plugin;
	private final Feedback feedback;

	public CinemaCommand(CinemaPlugin plugin) {
		this.plugin = plugin;
		this.feedback = new Feedback(plugin);
	}

	private int vote(CommandContext<CommandSourceStack> context, boolean yes) {
		if (context.getSource().getExecutor() instanceof Player player) {
			plugin.getScreens().votes().vote(player, yes);
		}
		return Command.SINGLE_SUCCESS;
	}

	public LiteralCommandNode<CommandSourceStack> build() {
		return Commands.literal("cinema")
				.executes(this::menu)
				.then(Commands.literal("vote").executes(c -> vote(c, true))
						.then(Commands.literal("yes").executes(c -> vote(c, true)))
						.then(Commands.literal("no").executes(c -> vote(c, false))))
				.then(Commands.literal("reload").requires(this::admin).executes(this::reload))
				.then(Commands.literal("status").requires(this::control).executes(this::status))
				.then(Commands.literal("tools").requires(this::admin).executes(c -> tools(c, false))
						.then(Commands.literal("update").executes(c -> tools(c, true))))
				.then(Commands.literal("files").requires(this::admin).executes(this::files))
				.then(Commands.literal("playlist").requires(this::control).then(Arguments.screen(plugin)
						.executes(c -> playlist(c, ""))
						.then(Commands.argument("prefix", StringArgumentType.word()).executes(c ->
								playlist(c, StringArgumentType.getString(c, "prefix"))))))
				.then(Commands.literal("cache").requires(this::admin)
						.then(Arguments.source(plugin).executes(this::cache)))
				.then(screenCommands())
				.then(Commands.literal("play").requires(this::control).then(Arguments.screen(plugin)
						.then(Arguments.source(plugin).executes(c -> play(c, false)))))
				.then(Commands.literal("queue").requires(this::control).then(Arguments.screen(plugin)
						.then(Arguments.source(plugin).executes(c -> play(c, true)))))
				.then(Commands.literal("pause").requires(this::control).then(Arguments.screen(plugin).executes(c -> simple(c, "pause"))))
				.then(Commands.literal("resume").requires(this::control).then(Arguments.screen(plugin).executes(c -> simple(c, "resume"))))
				.then(Commands.literal("stop").requires(this::control).then(Arguments.screen(plugin).executes(c -> simple(c, "stop"))))
				.then(Commands.literal("skip").requires(this::control).then(Arguments.screen(plugin).executes(c -> simple(c, "skip"))))
				.then(Commands.literal("seek").requires(this::control).then(Arguments.screen(plugin).then(Arguments.time().executes(this::seek))))
				.then(Commands.literal("loop").requires(this::control).then(Arguments.screen(plugin)
						.then(Commands.argument("enabled", BoolArgumentType.bool()).executes(this::loop))))
				.build();
	}

	private com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> screenCommands() {
		return Commands.literal("screen").requires(this::admin)
				.then(Commands.literal("create").then(Commands.argument("name", StringArgumentType.word())
						.executes(c -> create(c, 4F, 2.25F))
						.then(Commands.argument("width", FloatArgumentType.floatArg(0.5F, 64F))
								.executes(c -> create(c, FloatArgumentType.getFloat(c, "width"),
										FloatArgumentType.getFloat(c, "width") * 9F / 16F))
								.then(Commands.argument("height", FloatArgumentType.floatArg(0.25F, 64F))
										.executes(c -> create(c, FloatArgumentType.getFloat(c, "width"),
												FloatArgumentType.getFloat(c, "height")))))))
				.then(Commands.literal("remove").then(Arguments.screen(plugin).executes(this::remove)))
				.then(Commands.literal("lock").then(Arguments.screen(plugin)
						.then(Commands.argument("locked", BoolArgumentType.bool()).executes(this::lock))))
				.then(Commands.literal("link").then(Arguments.screen(plugin)
						.then(Arguments.screen(plugin, "main").executes(this::link))))
				.then(Commands.literal("unlink").then(Arguments.screen(plugin).executes(this::unlink)))
				.then(Commands.literal("guard").then(Arguments.screen(plugin)
						.then(Commands.argument("guarded", BoolArgumentType.bool()).executes(this::guard))))
				.then(Commands.literal("list").executes(this::list))
				.then(Commands.literal("tp").then(Arguments.screen(plugin).executes(this::teleport)))
				.then(Commands.literal("move").then(Arguments.screen(plugin).executes(this::move)))
				.then(Commands.literal("info").then(Arguments.screen(plugin).executes(this::info)))
				.then(Commands.literal("resize").then(Arguments.screen(plugin)
						.then(Commands.argument("width", FloatArgumentType.floatArg(0.5F, 64F))
								.then(Commands.argument("height", FloatArgumentType.floatArg(0.25F, 64F))
										.executes(this::resize)))))
				.then(Commands.literal("volume").then(Arguments.screen(plugin)
						.then(Commands.argument("percent", IntegerArgumentType.integer(0, 200)).executes(this::volume))))
				.then(Commands.literal("radius").then(Arguments.screen(plugin)
						.then(Commands.argument("blocks", IntegerArgumentType.integer(1, 512)).executes(this::radius))));
	}

	private boolean control(CommandSourceStack source) {
		return source.getSender().hasPermission(CONTROL) || source.getSender().hasPermission(ADMIN);
	}

	/** Opens the menu of the mod, or tells a player without the mod how to get it. */
	private int menu(CommandContext<CommandSourceStack> context) {
		if (!(context.getSource().getExecutor() instanceof Player player)) {
			feedback.send(context.getSource().getSender(), "players-only");
			return 0;
		}
		if (!plugin.getClients().hasMod(player)) {
			feedback.send(player, "window-needs-mod");
			return 0;
		}
		plugin.getScreens().sendMenu(player, true);
		return Command.SINGLE_SUCCESS;
	}

	private boolean admin(CommandSourceStack source) {
		return source.getSender().hasPermission(ADMIN);
	}

	private ScreenManager screens() {
		return plugin.getScreens();
	}

	// general

	private int reload(CommandContext<CommandSourceStack> context) {
		plugin.reload();
		feedback.send(context.getSource().getSender(), "reloaded");
		return Command.SINGLE_SUCCESS;
	}

	private int status(CommandContext<CommandSourceStack> context) {
		CommandSender sender = context.getSource().getSender();
		long cacheMb = plugin.getImporter() == null ? 0 : plugin.getImporter().library().usedBytes() >> 20;
		feedback.send(sender, "status",
				"count", String.valueOf(plugin.getClients().count()),
				"screens", String.valueOf(screens().fixedScreens().size()),
				"port", plugin.getRelay() == null ? "-" : String.valueOf(plugin.getRelay().port()),
				"cache", String.valueOf(cacheMb));
		return Command.SINGLE_SUCCESS;
	}

	private int tools(CommandContext<CommandSourceStack> context, boolean update) {
		CommandSender sender = context.getSource().getSender();
		if (update) {
			feedback.send(sender, "tools-updating");
			plugin.prepareTools(true).whenComplete((ignored, error) ->
					Bukkit.getScheduler().runTask(plugin, () -> printTools(sender)));
			return Command.SINGLE_SUCCESS;
		}
		printTools(sender);
		return Command.SINGLE_SUCCESS;
	}

	private void printTools(CommandSender sender) {
		feedback.send(sender, "tools-header");
		for (Tool tool : Tool.values()) {
			ToolManager.Status status = plugin.getTools().status(tool);
			feedback.send(sender, status.ready() ? "tools-ready" : "tools-missing",
					"tool", tool.command(),
					"detail", status.ready() ? status.version() + " (" + status.path() + ")" : status.problem());
		}
	}

	private int cache(CommandContext<CommandSourceStack> context) {
		CommandSender sender = context.getSource().getSender();
		MediaSource source = source(context);
		if (source == null) {
			return 0;
		}
		feedback.send(sender, "loading", "source", source.kind().label());
		plugin.getImporter().load(source, null).whenComplete((entry, error) -> Bukkit.getScheduler().runTask(plugin,
				() -> {
					if (error != null) {
						feedback.send(sender, "failed", "reason", Feedback.reason(error));
					} else {
						feedback.send(sender, "cached", "title", entry.title());
					}
				}));
		return Command.SINGLE_SUCCESS;
	}

	// screens

	private int create(CommandContext<CommandSourceStack> context, float width, float height) {
		if (!(context.getSource().getSender() instanceof Player player)) {
			feedback.send(context.getSource().getSender(), "players-only");
			return 0;
		}
		String name = StringArgumentType.getString(context, "name").toLowerCase(Locale.ROOT);
		if (name.equals(Arguments.HERE) || screens().byName(name) != null) {
			feedback.send(player, "screen-exists", "name", name);
			return 0;
		}
		Placement placement = placement(player, width, height);
		if (placement == null) {
			feedback.send(player, "no-target-block");
			return 0;
		}
		CinemaScreen created = screens().createFixed(name, placement.center(), placement.yaw(), 0F, width, height, 0F);
		// a screen placed by command stays until removed by command: the menu can't remove it
		screens().setGuarded(created, true);
		feedback.send(player, "screen-created", "name", name, "width", fmt(width), "height", fmt(height));
		return Command.SINGLE_SUCCESS;
	}

	private static Placement placement(Player player, float width, float height) {
		return Placement.at(player, width, height);
	}

	private CinemaScreen screen(CommandContext<CommandSourceStack> context) {
		CommandSender sender = context.getSource().getSender();
		String name = StringArgumentType.getString(context, "screen");
		CinemaScreen screen;
		if (name.equalsIgnoreCase(Arguments.HERE)) {
			Location location = context.getSource().getLocation();
			screen = location.getWorld() == null ? null : screens().nearest(location, 64);
		} else {
			screen = screens().byName(name);
		}
		if (screen == null) {
			feedback.send(sender, "screen-not-found", "name", name);
		}
		if (screen != null && screen.isLocked() && !sender.hasPermission(ADMIN)) {
			feedback.send(sender, "screen-locked");
			return null;
		}
		return screen;
	}

	private int remove(CommandContext<CommandSourceStack> context) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		screens().remove(screen);
		// a name taken twice by an older version: take them all
		for (CinemaScreen same = screens().byName(screen.getName()); same != null;
		     same = screens().byName(screen.getName())) {
			screens().remove(same);
		}
		feedback.send(context.getSource().getSender(), "screen-removed", "name", screen.getName());
		return Command.SINGLE_SUCCESS;
	}

	private int list(CommandContext<CommandSourceStack> context) {
		CommandSender sender = context.getSource().getSender();
		var all = screens().fixedScreens();
		if (all.isEmpty()) {
			feedback.send(sender, "screen-list-empty");
			return Command.SINGLE_SUCCESS;
		}
		feedback.send(sender, "screen-list-header", "count", String.valueOf(all.size()));
		for (CinemaScreen screen : all) {
			TagResolver tp = Placeholder.styling("tp",
					ClickEvent.runCommand("/cinema screen tp " + screen.getName()),
					HoverEvent.showText(Component.text("/cinema screen tp " + screen.getName())));
			feedback.sendResolved(sender, "screen-list-entry", tp,
					Placeholder.unparsed("name", screen.getName()),
					Placeholder.unparsed("world", screen.getWorld()),
					Placeholder.unparsed("x", String.valueOf((int) Math.floor(screen.getX()))),
					Placeholder.unparsed("y", String.valueOf((int) Math.floor(screen.getY()))),
					Placeholder.unparsed("z", String.valueOf((int) Math.floor(screen.getZ()))),
					Placeholder.unparsed("state", state(screen)));
		}
		return Command.SINGLE_SUCCESS;
	}

	private int info(CommandContext<CommandSourceStack> context) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		long now = ScreenManager.now();
		feedback.send(context.getSource().getSender(), "screen-info",
				"name", screen.getName(),
				"state", state(screen),
				"title", screen.getMedia() == null ? "-" : screen.getMedia().title(),
				"position", TimeFormat.format(screen.positionNanos(now)),
				"duration", screen.getMedia() == null ? "-" : TimeFormat.format(screen.getMedia().durationNanos()),
				"queue", String.valueOf(screen.getQueue().size()),
				"width", fmt(screen.getWidth()), "height", fmt(screen.getHeight()),
				"volume", String.valueOf(Math.round(screen.getVolume() * 100)),
				"radius", String.valueOf(screen.getHearRadius()));
		return Command.SINGLE_SUCCESS;
	}

	private static String state(CinemaScreen screen) {
		return screen.getPhase().name().toLowerCase(Locale.ROOT);
	}

	private int teleport(CommandContext<CommandSourceStack> context) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		if (!(context.getSource().getExecutor() instanceof Player player)) {
			feedback.send(context.getSource().getSender(), "players-only");
			return 0;
		}
		World world = Bukkit.getWorld(screen.getWorld());
		if (world == null) {
			feedback.send(player, "screen-not-found", "name", screen.getName());
			return 0;
		}
		double yawRad = Math.toRadians(screen.getYaw());
		double distance = Math.max(3, screen.getWidth());
		Location spot = new Location(world,
				screen.getX() - Math.sin(yawRad) * distance,
				screen.getY() - screen.getHeight() / 2.0,
				screen.getZ() + Math.cos(yawRad) * distance,
				screen.getYaw() + 180F, 0F);
		player.teleportAsync(spot);
		return Command.SINGLE_SUCCESS;
	}

	private int move(CommandContext<CommandSourceStack> context) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		if (!(context.getSource().getSender() instanceof Player player)) {
			feedback.send(context.getSource().getSender(), "players-only");
			return 0;
		}
		Placement placement = placement(player, screen.getWidth(), screen.getHeight());
		if (placement == null) {
			feedback.send(player, "no-target-block");
			return 0;
		}
		screen.place(placement.center(), placement.yaw(), 0F);
		screens().changed(screen);
		feedback.send(player, "screen-moved", "name", screen.getName());
		return Command.SINGLE_SUCCESS;
	}

	private int resize(CommandContext<CommandSourceStack> context) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		float width = FloatArgumentType.getFloat(context, "width");
		float height = FloatArgumentType.getFloat(context, "height");
		// keep the bottom left corner where it was: the screen grows right and up
		double rad = Math.toRadians(screen.getYaw());
		double along = (width - screen.getWidth()) / 2.0;
		screen.setX(screen.getX() + Math.cos(rad) * along);
		screen.setZ(screen.getZ() + Math.sin(rad) * along);
		screen.setY(screen.getY() - screen.getHeight() / 2.0 + height / 2.0);
		screen.setWidth(width);
		screen.setHeight(height);
		screens().changed(screen);
		feedback.send(context.getSource().getSender(), "screen-resized", "name", screen.getName(),
				"width", fmt(width), "height", fmt(height));
		return Command.SINGLE_SUCCESS;
	}

	private int volume(CommandContext<CommandSourceStack> context) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		int percent = IntegerArgumentType.getInteger(context, "percent");
		screen.setVolume(percent / 100F);
		screens().changed(screen);
		feedback.send(context.getSource().getSender(), "screen-volume", "name", screen.getName(),
				"volume", String.valueOf(percent));
		return Command.SINGLE_SUCCESS;
	}

	private int radius(CommandContext<CommandSourceStack> context) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		int blocks = IntegerArgumentType.getInteger(context, "blocks");
		screen.setHearRadius(blocks);
		screens().changed(screen);
		feedback.send(context.getSource().getSender(), "screen-radius", "name", screen.getName(),
				"radius", String.valueOf(blocks));
		return Command.SINGLE_SUCCESS;
	}

	private int link(CommandContext<CommandSourceStack> context) {
		CinemaScreen mirror = screen(context);
		if (mirror == null) {
			return 0;
		}
		CommandSender sender = context.getSource().getSender();
		CinemaScreen main = screens().byName(StringArgumentType.getString(context, "main"));
		if (main == null) {
			feedback.send(sender, "screen-not-found", "name", StringArgumentType.getString(context, "main"));
			return 0;
		}
		if (!screens().link(mirror, main)) {
			feedback.send(sender, "link-failed");
			return 0;
		}
		feedback.send(sender, "linked", "name", mirror.getName(), "main", screens().controlled(mirror).getName());
		return Command.SINGLE_SUCCESS;
	}

	private int guard(CommandContext<CommandSourceStack> context) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		boolean guarded = BoolArgumentType.getBool(context, "guarded");
		screens().setGuarded(screen, guarded);
		feedback.send(context.getSource().getSender(), guarded ? "screen-guarded-on" : "screen-guarded-off",
				"name", screen.getName());
		return Command.SINGLE_SUCCESS;
	}

	private int unlink(CommandContext<CommandSourceStack> context) {
		CinemaScreen mirror = screen(context);
		if (mirror == null) {
			return 0;
		}
		screens().unlink(mirror);
		feedback.send(context.getSource().getSender(), "unlinked", "name", mirror.getName());
		return Command.SINGLE_SUCCESS;
	}

	private int lock(CommandContext<CommandSourceStack> context) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		boolean locked = BoolArgumentType.getBool(context, "locked");
		screens().setLocked(screen, locked);
		feedback.send(context.getSource().getSender(), locked ? "screen-locked-on" : "screen-locked-off",
				"name", screen.getName());
		return Command.SINGLE_SUCCESS;
	}

	/** Lists the admin's own files in the media folder, renaming unsafe names first. */
	private int files(CommandContext<CommandSourceStack> context) {
		CommandSender sender = context.getSource().getSender();
		var files = plugin.getImporter().library().localFiles();
		if (files.isEmpty()) {
			feedback.send(sender, "files-empty", "folder", plugin.getImporter().library().folder().toString());
			return Command.SINGLE_SUCCESS;
		}
		feedback.send(sender, "files-header", "count", String.valueOf(files.size()));
		for (String file : files) {
			feedback.send(sender, "files-entry", "file", file);
		}
		return Command.SINGLE_SUCCESS;
	}

	/** Plays every own file whose name starts with {@code prefix}, in name order, round and round. */
	private int playlist(CommandContext<CommandSourceStack> context, String prefix) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		CommandSender sender = context.getSource().getSender();
		java.util.List<String> inputs = new java.util.ArrayList<>();
		for (String file : plugin.getImporter().library().localFiles()) {
			if (file.startsWith(prefix.toLowerCase(Locale.ROOT))) {
				inputs.add("file:" + file);
			}
		}
		if (inputs.isEmpty()) {
			feedback.send(sender, "files-empty", "folder", plugin.getImporter().library().folder().toString());
			return 0;
		}
		int count = screens().playlist(screen, inputs);
		feedback.send(sender, "playlist-started", "name", screen.getName(), "count", String.valueOf(count));
		return Command.SINGLE_SUCCESS;
	}

	// playback

	private MediaSource source(CommandContext<CommandSourceStack> context) {
		CommandSender sender = context.getSource().getSender();
		if (plugin.getImporter() == null) {
			feedback.send(sender, "relay-disabled");
			return null;
		}
		MediaSource source = MediaSource.parse(StringArgumentType.getString(context, "source"),
				plugin.getImporter().settings().directLinks());
		if (source == null) {
			feedback.send(sender, "source-invalid");
		}
		return source;
	}

	private int play(CommandContext<CommandSourceStack> context, boolean queue) {
		CommandSender sender = context.getSource().getSender();
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		MediaSource source = source(context);
		if (source == null) {
			return 0;
		}
		if (queue && screen.getMedia() != null) {
			if (!screens().enqueue(screen, StringArgumentType.getString(context, "source"))) {
				feedback.send(sender, "queue-full");
				return 0;
			}
			feedback.send(sender, "queued", "name", screen.getName(),
					"position", String.valueOf(screen.getQueue().size()));
			return Command.SINGLE_SUCCESS;
		}
		feedback.send(sender, "loading", "source", source.kind().label());
		screens().play(screen, source, (entry, error) -> {
			if (error != null) {
				feedback.send(sender, "failed", "reason", Feedback.reason(error));
			} else {
				feedback.send(sender, "ready", "title", entry.title(), "name", screen.getName());
			}
		});
		return Command.SINGLE_SUCCESS;
	}

	private int simple(CommandContext<CommandSourceStack> context, String action) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		CommandSender sender = context.getSource().getSender();
		switch (action) {
			case "pause" -> screens().pause(screen);
			case "resume" -> screens().resume(screen);
			case "stop" -> screens().stop(screen);
			default -> {
				if (!screens().skip(screen)) {
					feedback.send(sender, "nothing-queued", "name", screen.getName());
					return Command.SINGLE_SUCCESS;
				}
			}
		}
		String key = switch (action) {
			case "pause" -> "paused";
			case "resume" -> "resumed";
			case "stop" -> "stopped";
			default -> "skipped";
		};
		feedback.send(sender, key, "name", screen.getName());
		return Command.SINGLE_SUCCESS;
	}

	private int seek(CommandContext<CommandSourceStack> context) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		CommandSender sender = context.getSource().getSender();
		String text = StringArgumentType.getString(context, "time");
		long now = ScreenManager.now();
		boolean relative = text.startsWith("+") || text.startsWith("-");
		long amount = TimeFormat.parse(relative ? text.substring(1) : text);
		if (amount < 0) {
			feedback.send(sender, "time-invalid");
			return 0;
		}
		long target = !relative ? amount
				: screen.positionNanos(now) + (text.startsWith("+") ? amount : -amount);
		screens().seek(screen, Math.max(0, target));
		feedback.send(sender, "seeked", "name", screen.getName(), "time", TimeFormat.format(Math.max(0, target)));
		return Command.SINGLE_SUCCESS;
	}

	private int loop(CommandContext<CommandSourceStack> context) {
		CinemaScreen screen = screen(context);
		if (screen == null) {
			return 0;
		}
		boolean enabled = BoolArgumentType.getBool(context, "enabled");
		screens().setLoop(screen, enabled);
		feedback.send(context.getSource().getSender(), enabled ? "loop-on" : "loop-off", "name", screen.getName());
		return Command.SINGLE_SUCCESS;
	}

	private static String fmt(float value) {
		return value == Math.floor(value) ? String.valueOf((int) value) : String.format(Locale.ROOT, "%.2f", value);
	}
}
