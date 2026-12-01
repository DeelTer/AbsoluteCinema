package ru.deelter.absolutecinema.plugin.net;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jspecify.annotations.NonNull;
import ru.deelter.absolutecinema.plugin.CinemaPlugin;
import ru.deelter.absolutecinema.plugin.screen.ScreenManager;
import ru.deelter.absolutecinema.sync.Protocol;
import ru.deelter.absolutecinema.sync.WindowPose;
import ru.deelter.absolutecinema.sync.Wire;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which players run the mod, and every message from them. Each client may send 40 messages a second, each at most 2.5 KB (a pasted link),
 * anything else is dropped before it is read. Clock probes are answered at once with the moment they
 * were handled, the rest goes to the {@link ScreenManager}.
 */
public final class ClientRegistry implements PluginMessageListener, Listener {

	private static final int MAX_MESSAGE = 2560;
	private static final int MAX_PER_SECOND = 40;

	private final CinemaPlugin plugin;
	private final Set<UUID> modded = ConcurrentHashMap.newKeySet();
	/** Told about a version mismatch this connection already. */
	private final Set<UUID> mismatched = ConcurrentHashMap.newKeySet();
	private final java.util.Map<UUID, Long> lastHello = new ConcurrentHashMap<>();
	/** Each modded player's relay token, and the reverse, for the relay's check. */
	private final java.util.Map<UUID, String> tokens = new ConcurrentHashMap<>();
	private final Set<String> liveTokens = ConcurrentHashMap.newKeySet();
	private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

	private String tokenFor(Player player) {
		return tokens.computeIfAbsent(player.getUniqueId(), id -> {
			byte[] bytes = new byte[24];
			RANDOM.nextBytes(bytes);
			String token = java.util.HexFormat.of().formatHex(bytes);
			liveTokens.add(token);
			return token;
		});
	}

	/** Whether a token belongs to a player online now. */
	public boolean validToken(String token) {
		return liveTokens.contains(token);
	}
	private final Map<UUID, Window> windows = new ConcurrentHashMap<>();
	private ScreenManager screens;

	private static final class Window {
		private long start;
		private int count;

		synchronized boolean accept(long now) {
			if (now - start >= 1_000_000_000L) {
				start = now;
				count = 0;
			}
			return ++count <= MAX_PER_SECOND;
		}
	}

	public ClientRegistry(CinemaPlugin plugin) {
		this.plugin = plugin;
	}

	public void attach(ScreenManager screens) {
		this.screens = screens;
	}

	@Override
	public void onPluginMessageReceived(@NonNull String channel, @NonNull Player player, byte @NonNull [] message) {
		long now = System.nanoTime();
		if (!Protocol.CHANNEL.equals(channel) || message.length == 0 || message.length > MAX_MESSAGE) {
			return;
		}
		if (!windows.computeIfAbsent(player.getUniqueId(), ignored -> new Window()).accept(now)) {
			return;
		}
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
			byte kind = in.readByte();
			if (kind == Protocol.C_HELLO) {
				hello(player, in.readInt());
				return;
			}
			if (!modded.contains(player.getUniqueId())) {
				return;
			}
			switch (kind) {
				case Protocol.C_PING -> {
					long clientNanos = in.readLong();
					send(player, Protocol.S_PONG, out -> {
						out.writeLong(clientNanos);
						out.writeLong(now);
					});
				}
				case Protocol.C_BUFFER -> screens.onBuffer(player, Wire.readUuid(in), in.readInt(), in.readLong(),
						in.readBoolean());
				case Protocol.C_POSITION -> screens.onPosition(player, Wire.readUuid(in), in.readInt(), in.readLong());
				case Protocol.C_WINDOW_POSE -> screens.onWindowPose(player, WindowPose.read(in));
				case Protocol.C_CONTROL -> screens.onControl(player, Wire.readUuid(in), in.readByte(), in.readLong());
				case Protocol.C_CREATE -> screens.onCreate(player, in.readByte(), in.readFloat(), in.readFloat(),
						in.readFloat(), Wire.readString(in), readLink(in));
				case Protocol.C_PLAY -> screens.onPlay(player, Wire.readUuid(in), in.readBoolean(), readLink(in));
				case Protocol.C_RESYNC -> screens.onResync(player, Wire.readUuid(in));
				case Protocol.C_QUEUE -> screens.onQueue(player, Wire.readUuid(in), in.readInt(), in.readByte(),
						in.readInt(), in.readInt());
				default -> {
					// a newer client
				}
			}
		} catch (IOException e) {
			plugin.getSLF4JLogger().debug("Malformed message from {}", player.getName(), e);
		}
	}

	private void hello(Player player, int version) {
		if (version != Protocol.VERSION) {
			// say so, once per connection: a newer client reads the answer, every player reads the chat
			if (mismatched.add(player.getUniqueId())) {
				plugin.getSLF4JLogger().info("{} has AbsoluteCinema with protocol {}, the server speaks {}",
						player.getName(), version, Protocol.VERSION);
				sendRaw(player, encode(Protocol.S_HELLO, out -> out.writeInt(Protocol.VERSION)));
				var message = plugin.getLang().getMessage(version < Protocol.VERSION ? "version-client-old"
						: "version-server-old", player);
				if (message != null) {
					player.sendMessage(message);
				}
			}
			return;
		}
		long now = System.nanoTime();
		if (!modded.add(player.getUniqueId())) {
			// a repeated hello: the client missed our answer (it can be dropped while the client is still
			// registering the channel) or moved here through a proxy. Answer again, at most every few seconds.
			Long last = lastHello.get(player.getUniqueId());
			if (last != null && now - last < 3_000_000_000L) {
				return;
			}
		}
		lastHello.put(player.getUniqueId(), now);
		// the player may download from now on: not a second later, when the relay first asks
		plugin.refreshAddresses();
		send(player, Protocol.S_HELLO, out -> out.writeInt(Protocol.VERSION));
		advertiseRelay(player);
		if (screens != null) {
			screens.onHello(player);
		}
	}

	/** Links may be longer than {@link Wire#MAX_STRING}. */
	private static String readLink(DataInputStream in) throws IOException {
		String value = in.readUTF();
		return value.length() > 2000 ? value.substring(0, 2000) : value;
	}

	/** Encodes a message once, to send the same bytes to many players. */
	public static byte[] encode(byte kind, Writer writer) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeByte(kind);
			writer.write(out);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
		return bytes.toByteArray();
	}

	public void sendRaw(Player player, byte[] message) {
		if (modded.contains(player.getUniqueId())) {
			player.sendPluginMessage(plugin, Protocol.CHANNEL, message);
		}
	}

	public void send(Player player, byte kind, Writer writer) {
		if (!modded.contains(player.getUniqueId()) && kind != Protocol.S_HELLO) {
			return;
		}
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeByte(kind);
			writer.write(out);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
		player.sendPluginMessage(plugin, Protocol.CHANNEL, bytes.toByteArray());
	}

	public void advertiseRelay(Player player) {
		send(player, Protocol.S_RELAY, out -> {
			out.writeInt(plugin.getRelay() == null ? 0 : plugin.getRelay().port());
			Wire.writeString(out, plugin.getConfig().getString("relay.public-host", ""));
			// appended: older mods stop reading before it
			Wire.writeString(out, tokenFor(player));
		});
	}

	public boolean hasMod(Player player) {
		return modded.contains(player.getUniqueId());
	}

	public int count() {
		return modded.size();
	}

	@EventHandler
	public void onQuit(PlayerQuitEvent event) {
		UUID id = event.getPlayer().getUniqueId();
		if (screens != null) {
			screens.onQuit(event.getPlayer());
		}
		windows.remove(id);
		modded.remove(id);
		mismatched.remove(id);
		lastHello.remove(id);
		String token = tokens.remove(id);
		if (token != null) {
			liveTokens.remove(token);
		}
	}

	@EventHandler
	public void onWorldChange(PlayerChangedWorldEvent event) {
		if (screens != null && hasMod(event.getPlayer())) {
			// the player's own screen stays where it was, for the grace period
			screens.onHello(event.getPlayer());
		}
	}

	@FunctionalInterface
	public interface Writer {
		void write(DataOutputStream out) throws IOException;
	}
}
