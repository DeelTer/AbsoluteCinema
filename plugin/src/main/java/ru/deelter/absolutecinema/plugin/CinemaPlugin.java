package ru.deelter.absolutecinema.plugin;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import lombok.Getter;
import org.bukkit.plugin.java.JavaPlugin;
import ru.deelter.absolutecinema.plugin.command.CinemaCommand;
import ru.deelter.absolutecinema.plugin.command.WindowCommand;
import ru.deelter.absolutecinema.plugin.language.Lang;
import ru.deelter.absolutecinema.plugin.net.ClientRegistry;
import ru.deelter.absolutecinema.plugin.relay.ImportSettings;
import ru.deelter.absolutecinema.plugin.relay.MediaImporter;
import ru.deelter.absolutecinema.plugin.relay.MediaLibrary;
import ru.deelter.absolutecinema.plugin.relay.MediaRelay;
import ru.deelter.absolutecinema.plugin.screen.ScreenManager;
import ru.deelter.absolutecinema.plugin.screen.ScreenStorage;
import ru.deelter.absolutecinema.plugin.screen.SyncSettings;
import ru.deelter.absolutecinema.plugin.tools.ToolManager;
import ru.deelter.absolutecinema.sync.Protocol;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

@Getter
public final class CinemaPlugin extends JavaPlugin {


	private Lang lang;
	private ClientRegistry clients;
	private ToolManager tools;
	private MediaRelay relay;
	private MediaImporter importer;
	private ScreenStorage storage;
	private ru.deelter.absolutecinema.plugin.relay.LiveStreams lives;
	private ScreenManager screens;
	/** Addresses of players online, refreshed every second, for the relay to check. */
	private volatile java.util.Set<java.net.InetAddress> playerAddresses = java.util.Set.of();

	@Override
	public void onEnable() {
		saveDefaultConfig();
		getConfig().options().copyDefaults(true);
		saveConfig();
		lang = new Lang(this);
		Path relayRoot = getDataPath().resolve("relay");
		tools = new ToolManager(getSLF4JLogger(), getDataPath(), relayRoot.resolve("natives"));
		prepareTools(false);
		MediaImporter.cleanTemp(relayRoot);

		clients = new ClientRegistry(this);
		try {
			MediaLibrary library = new MediaLibrary(relayRoot.resolve("media"), cacheLimit());
			importer = new MediaImporter(getSLF4JLogger(), tools, library, () -> screens == null
					? java.util.Set.of() : screens.pinnedMediaSnapshot(), ImportSettings.from(getConfig().getConfigurationSection("sources")));
			// background music for pictures: the bundled tracks once, then whatever the admin keeps there
			java.nio.file.Path music = getDataPath().resolve("music");
			if (!java.nio.file.Files.isDirectory(music)) {
				for (String track : java.util.List.of("elevator_music_1.ogg", "elevator_music_2.ogg")) {
					saveResource("music/" + track, false);
				}
			}
			if (getConfig().getBoolean("sources.image-music", true)) {
				importer.setMusicFolder(music);
			}
			storage = new ScreenStorage(getSLF4JLogger(), getDataPath(), getConfig().getConfigurationSection("storage"));
		} catch (Exception e) {
			getSLF4JLogger().error("Cannot start AbsoluteCinema storage, disabling", e);
			getServer().getPluginManager().disablePlugin(this);
			return;
		}
		startRelay();
		lives = new ru.deelter.absolutecinema.plugin.relay.LiveStreams(getSLF4JLogger(), tools, relayRoot);
		screens = new ScreenManager(this, clients, importer, storage, SyncSettings.from(getConfig()), lives);
		clients.attach(screens);
		screens.load();

		getServer().getMessenger().registerIncomingPluginChannel(this, Protocol.CHANNEL, clients);
		getServer().getMessenger().registerOutgoingPluginChannel(this, Protocol.CHANNEL);
		getServer().getPluginManager().registerEvents(clients, this);
		getServer().getScheduler().runTaskTimer(this, screens::tick, 1L, 1L);
		getServer().getScheduler().runTaskTimer(this, this::refreshAddresses, 1L, 20L);

		// imports nobody played for relay.keep-days go, once an hour, off the main thread
		getServer().getScheduler().runTaskTimerAsynchronously(this, () -> {
			if (importer == null || screens == null) {
				return;
			}
			java.util.Set<String> pinned = screens.pinnedMediaSnapshot();
			int removed = importer.library().removeOlderThan(getConfig().getInt("relay.keep-days", 3), pinned);
			if (removed > 0) {
				getSLF4JLogger().info("Removed {} media not played for {} days", removed,
						getConfig().getInt("relay.keep-days", 3));
			}
		}, 20L * 60, 20L * 3600);

		getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
			event.registrar().register(new CinemaCommand(this).build(), "AbsoluteCinema screens and playback");
			event.registrar().register(new WindowCommand(this).build(), "Your own AbsoluteCinema window");
		});
	}

	@Override
	public void onDisable() {
		if (screens != null) {
			screens.saveAll();
		}
		if (lives != null) {
			lives.close();
		}
		stopRelay();
		if (importer != null) {
			importer.close();
		}
		if (tools != null) {
			tools.close();
		}
		if (storage != null) {
			storage.close();
		}
	}

	public CompletableFuture<Void> prepareTools(boolean forceUpdate) {
		return tools.prepare(ToolManager.Settings.from(getConfig().getConfigurationSection("tools"),
				getConfig().getConfigurationSection("natives")), forceUpdate);
	}

	private long cacheLimit() {
		return Math.max(256, getConfig().getLong("relay.cache-limit-mb", 10240)) << 20;
	}

	private void startRelay() {
		startRelay(1);
	}

	/** Starts the relay; a port still held by the last run often frees up a few seconds later, so try again. */
	private void startRelay(int attempt) {
		if (!getConfig().getBoolean("relay.enabled", true)) {
			getSLF4JLogger().warn("relay.enabled is false: players can't get media or FFmpeg from this server");
			return;
		}
		try {
			relay = new MediaRelay(getDataPath().resolve("relay"), getConfig().getString("relay.bind-host", "0.0.0.0"),
					getConfig().getInt("relay.port", 8765), getConfig().getInt("relay.max-connections", 64));
			boolean onlyPlayers = getConfig().getBoolean("relay.players-only", true);
			relay.restrict(address -> !onlyPlayers || address.isLoopbackAddress() || playerAddresses.contains(address),
					getConfig().getInt("relay.per-ip-connections", 8),
					getConfig().getInt("relay.max-mbps-per-connection", 40));
			relay.acceptTokens(clients::validToken);
			getSLF4JLogger().info("Media relay listens on port {}", relay.port());
			if (attempt > 1) {
				for (var player : getServer().getOnlinePlayers()) {
					if (clients.hasMod(player)) {
						clients.advertiseRelay(player);
					}
				}
			}
		} catch (Exception e) {
			relay = null;
			int port = getConfig().getInt("relay.port", 8765);
			if (attempt < 6 && isEnabled()) {
				getSLF4JLogger().warn("Cannot start the media relay on port {}: {}. Trying again in 10 seconds ({}/5)",
						port, e.getMessage(), attempt);
				getServer().getScheduler().runTaskLater(this, () -> {
					if (relay == null) {
						startRelay(attempt + 1);
					}
				}, 200L);
			} else {
				getSLF4JLogger().error("Cannot start the media relay on port {}: {}. Is the port free? "
						+ "/cinema reload tries again", port, e.getMessage());
			}
		}
	}

	private void stopRelay() {
		if (relay != null) {
			relay.close();
			relay = null;
		}
	}

	/** Who may download from the relay: the addresses of the players online. Every second, and on a greeting. */
	public void refreshAddresses() {
		java.util.Set<java.net.InetAddress> addresses = new java.util.HashSet<>();
		for (var player : getServer().getOnlinePlayers()) {
			if (player.getAddress() != null) {
				addresses.add(player.getAddress().getAddress());
			}
		}
		playerAddresses = java.util.Set.copyOf(addresses);
	}

	public void reload() {
		reloadConfig();
		lang.reload();
		importer.configure(ImportSettings.from(getConfig().getConfigurationSection("sources")));
		importer.setMusicFolder(getConfig().getBoolean("sources.image-music", true) ? getDataPath().resolve("music") : null);
		importer.library().setLimit(cacheLimit());
		screens.configure(SyncSettings.from(getConfig()));
		stopRelay();
		startRelay();
		prepareTools(false);
		for (var player : getServer().getOnlinePlayers()) {
			if (clients.hasMod(player)) {
				clients.advertiseRelay(player);
			}
		}
	}
}
