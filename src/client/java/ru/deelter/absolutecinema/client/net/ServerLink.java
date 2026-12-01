package ru.deelter.absolutecinema.client.net;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.client.media.DownloadPacing;
import ru.deelter.absolutecinema.client.screen.ClientScreen;
import ru.deelter.absolutecinema.client.screen.ScreenRegistry;
import ru.deelter.absolutecinema.net.CinemaPayload;
import ru.deelter.absolutecinema.sync.ClockSync;
import ru.deelter.absolutecinema.sync.MediaInfo;
import ru.deelter.absolutecinema.sync.Phase;
import ru.deelter.absolutecinema.sync.Protocol;
import ru.deelter.absolutecinema.sync.ScreenInfo;
import ru.deelter.absolutecinema.sync.ScreenStatus;
import ru.deelter.absolutecinema.sync.Timeline;
import ru.deelter.absolutecinema.sync.Wire;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Connection to the AbsoluteCinema plugin: handshake, clock sync, the relay address, and every screen message.
 * <p>
 * After the handshake 8 clock probes go out a tick apart, so the offset is good before anything plays, then one
 * every 2 seconds. When the relay address arrives FFmpeg is fetched from it in the background, so by the time a
 * video starts the decoder is there. Nothing here can crash the game: a broken message is logged and dropped,
 * a missing decoder only shows on the screen.
 */
public final class ServerLink {

	private static final int BURST_PROBES = 8;
	private static final int STEADY_INTERVAL_TICKS = 20;
	private static final int HELLO_RETRY_TICKS = 40;
	private static final int MAX_HELLOS = 30;
	private static final int HELLO_SLOW_TICKS = 100;
	/** When this connection began, for the diagnosis. */
	private long joinedAt;
	private int reportTicks;

	/** What the server lets this player do from the menu. */
	public record Rights(boolean admin, boolean control, boolean ownScreens, boolean votes) {
	}

	private final ClockSync clock = new ClockSync(16);
	private Rights rights = new Rights(false, false, true, false);
	private final Path nativesDir = FabricLoader.getInstance().getGameDir().resolve("absolutecinema/natives");
	private boolean connected;
	private int probesSent;
	private int ticksToProbe;
	private int hellos;
	private URI relay;
	private volatile Path decoder;
	private volatile String decoderError;
	private CompletableFuture<Path> installing;
	private URI installingFrom;
	/** Out of the world since the last tick that had one: everything was stopped already. */
	private boolean away;

	public void register() {
		ScreenRegistry.INSTANCE.attach(this);
		ClientPlayNetworking.registerGlobalReceiver(CinemaPayload.TYPE, (payload, context) -> {
			byte[] data = payload.data();
			long receivedAt = System.nanoTime();
			if (data.length > 0) {
				context.client().execute(() -> receive(data, receivedAt));
			}
		});
		ClientPlayConnectionEvents.JOIN.register((listener, sender, mc) -> {
			// a fresh start on every join: behind a proxy (Velocity, Bungee) moving between servers is a join
			// without a disconnect, and the server we land on knows nothing of the last one
			ru.deelter.absolutecinema.client.Debug.log("joined a server: starting the handshake again");
			ru.deelter.absolutecinema.client.media.MediaPlayer.stopEverything();
			reset();
			hellos = 0;
			ticksToProbe = 1;
			joinedAt = System.nanoTime();
		});
		ClientPlayConnectionEvents.DISCONNECT.register((listener, mc) -> {
			// silence at once, on whatever thread this runs: a deferred task may never run if the game closes
			ru.deelter.absolutecinema.client.media.MediaPlayer.stopEverything();
			mc.execute(this::reset);
		});
		ClientTickEvents.END_CLIENT_TICK.register(this::tick);
	}

	private void tick(Minecraft mc) {
		ru.deelter.absolutecinema.client.media.MediaPlayer.watchWindow(mc);
		if (mc.getConnection() == null || mc.level == null) {
			// out of the world: a proxy moving us to another server (its "configuration" phase can hang for
			// minutes without a disconnect), or a loading screen. Nothing may keep playing meanwhile.
			if (!away) {
				away = true;
				ru.deelter.absolutecinema.client.Debug.log("left the world: stopping every screen");
				ru.deelter.absolutecinema.client.media.MediaPlayer.stopEverything();
				reset();
			}
			return;
		}
		away = false;
		if (!connected) {
			boolean channel = ClientPlayNetworking.canSend(CinemaPayload.TYPE);
			if (hellos < MAX_HELLOS && --ticksToProbe <= 0 && channel) {
				hellos++;
				// quick at first, then every few seconds for a while: a server just restarted can be slow to answer
				ticksToProbe = hellos < 5 ? HELLO_RETRY_TICKS : HELLO_SLOW_TICKS;
				ru.deelter.absolutecinema.client.Debug.log("hello {} to the server (protocol {})", hellos,
						Protocol.VERSION);
				send(Protocol.C_HELLO, out -> out.writeInt(Protocol.VERSION));
				if (hellos == 6 && !mismatchShown) {
					// the server has the plugin's channel but did not answer five greetings
					mismatchShown = true;
					AbsoluteCinema.LOGGER.warn("The server's AbsoluteCinema did not answer protocol {} yet",
							Protocol.VERSION);
					tellPlayer("absolutecinema.version.no_answer");
				}
			}
			return;
		}
		if (ru.deelter.absolutecinema.client.Debug.on() && ++reportTicks >= 100) {
			reportTicks = 0;
			ru.deelter.absolutecinema.client.DebugSnapshot.log(mc, this);
		}
		if (--ticksToProbe <= 0) {
			send(Protocol.C_PING, out -> out.writeLong(System.nanoTime()));
			probesSent++;
			ticksToProbe = probesSent < BURST_PROBES ? 1 : STEADY_INTERVAL_TICKS;
		}
		ScreenRegistry.INSTANCE.tick(mc);
	}

	private void receive(byte[] data, long receivedAt) {
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
			byte kind = in.readByte();
			if (kind == Protocol.S_HELLO) {
				if (in.readInt() == Protocol.VERSION) {
					if (mismatchShown) {
						tellPlayer("absolutecinema.version.connected_late");
					}
					ru.deelter.absolutecinema.client.Debug.log("the server answered: connected");
					connected = true;
					probesSent = 0;
					ticksToProbe = 1;
				} else if (!mismatchShown) {
					// the server answered with another version: greeting it again changes nothing
					hellos = MAX_HELLOS;
					mismatchShown = true;
					AbsoluteCinema.LOGGER.warn("The server runs another AbsoluteCinema version, update the mod");
					// the server says its version: say which side is behind
					tellPlayer("absolutecinema.version.mismatch");
				}
				return;
			}
			if (!connected) {
				return;
			}
			ScreenRegistry screens = ScreenRegistry.INSTANCE;
			switch (kind) {
				case Protocol.S_PONG -> {
					long sentAt = in.readLong();
					clock.addSample(sentAt, in.readLong(), receivedAt);
					DownloadPacing.INSTANCE.samplePing(receivedAt - sentAt, receivedAt);
				}
				case Protocol.S_RELAY -> {
					int port = in.readInt();
					String host = Wire.readString(in);
					// a newer plugin appends the relay token
					RelayAuth.set(in.available() > 0 ? Wire.readString(in) : "");
					ru.deelter.absolutecinema.client.Debug.log("relay announced: port {}, token {}", port,
							RelayAuth.present() ? "received" : "none (older plugin)");
					relay(port, host);
				}
				case Protocol.S_RESET -> screens.clear();
				case Protocol.S_MENU -> {
					boolean open = in.readBoolean();
					rights = new Rights(in.readBoolean(), in.readBoolean(), in.readBoolean(), in.readBoolean());
					if (open) {
						Minecraft mc = Minecraft.getInstance();
						mc.gui.setScreen(new ru.deelter.absolutecinema.client.gui.CinemaMenu(this,
								ru.deelter.absolutecinema.client.screen.Aim.lookedAt(mc, 64)));
					}
				}
				case Protocol.S_SCREEN -> screens.upsert(ScreenInfo.read(in));
				case Protocol.S_SCREEN_REMOVE -> screens.remove(Wire.readUuid(in));
				case Protocol.S_MEDIA -> screens.media(Wire.readUuid(in), in.readInt(), MediaInfo.read(in));
				case Protocol.S_MEDIA_CLEAR -> screens.clearMedia(Wire.readUuid(in), in.readInt());
				case Protocol.S_TIMELINE -> screens.timeline(Wire.readUuid(in), in.readInt(), Phase.of(in.readByte()),
						Timeline.read(in));
				case Protocol.S_QUEUE -> {
					UUID id = Wire.readUuid(in);
					int revision = in.readInt();
					int total = Math.clamp(in.readInt(), 0, 1000);
					int count = Math.clamp(in.readInt(), 0, total);
					List<String> queue = new ArrayList<>(count);
					for (int i = 0; i < count; i++) {
						queue.add(Wire.readString(in));
					}
					screens.queue(id, revision, total, List.copyOf(queue));
				}
				case Protocol.S_STATUS -> screens.status(Wire.readUuid(in), ScreenStatus.of(in.readByte()),
						in.readFloat());
				case Protocol.S_VIEWERS -> {
					UUID id = Wire.readUuid(in);
					int generation = in.readInt();
					int count = Math.clamp(in.readInt(), 0, 64);
					List<ClientScreen.Viewer> viewers = new ArrayList<>(count);
					for (int i = 0; i < count; i++) {
						viewers.add(new ClientScreen.Viewer(Wire.readUuid(in), in.readLong(), in.readBoolean()));
					}
					screens.viewers(id, generation, viewers);
				}
				default -> {
					// from a newer server
				}
			}
		} catch (IOException | RuntimeException e) {
			AbsoluteCinema.LOGGER.warn("Bad message from the server", e);
		}
	}

	/**
	 * The relay is always reached at the address of the game connection: a server can't send this client to
	 * some other host. A {@code public-host} is only honored if it names the same server.
	 */
	private void relay(int port, String host) {
		relay = null;
		RelayAuth.relay(null);
		Minecraft mc = Minecraft.getInstance();
		var connection = mc.getConnection();
		if (port < 1 || port > 65535 || connection == null
				|| !(connection.getConnection().getRemoteAddress() instanceof InetSocketAddress remote)
				|| remote.getAddress() == null) {
			return;
		}
		String peer = remote.getAddress().getHostAddress();
		ServerData server = mc.getCurrentServer();
		String joined = server == null ? "" : ServerAddress.parseString(server.ip).getHost();
		String chosen = !host.isEmpty() && host.equalsIgnoreCase(joined) ? joined : peer;
		try {
			relay = new URI("http", null, chosen, port, "/", null, null);
			RelayAuth.relay(relay);
			prepareDecoder();
		} catch (URISyntaxException e) {
			AbsoluteCinema.LOGGER.warn("Invalid relay address {}:{}", chosen, port);
		}
	}

	/** Fetches FFmpeg from the relay unless it is on disk already; repeated calls share one download. */
	public synchronized CompletableFuture<Path> prepareDecoder() {
		URI endpoint = relay;
		if (decoder != null) {
			return CompletableFuture.completedFuture(decoder);
		}
		Path local = SystemFfmpeg.find();
		if (local != null) {
			decoder = local;
			decoderError = null;
			AbsoluteCinema.LOGGER.info("Using FFmpeg from this computer: {}", local);
			return CompletableFuture.completedFuture(local);
		}
		if (endpoint == null) {
			return CompletableFuture.failedFuture(new IOException("the server has no media relay"));
		}
		if (installing != null && !installing.isDone() && endpoint.equals(installingFrom)) {
			return installing;
		}
		installingFrom = endpoint;
		installing = CompletableFuture.supplyAsync(() -> {
			try {
				return NativeInstaller.install(endpoint, nativesDir);
			} catch (Exception e) {
				throw new CompletionException(e);
			}
		}).whenComplete((path, error) -> {
			if (error == null) {
				decoder = path;
				decoderError = null;
				AbsoluteCinema.LOGGER.info("FFmpeg ready: {}", path);
			} else {
				decoderError = (error.getCause() != null ? error.getCause() : error).getMessage();
				AbsoluteCinema.LOGGER.warn("Cannot get FFmpeg from the server: {}", decoderError);
				// try again a bit later: without FFmpeg every screen stays black
				if (endpoint.equals(relay)) {
					CompletableFuture.delayedExecutor(30, java.util.concurrent.TimeUnit.SECONDS).execute(() -> {
						if (decoder == null && endpoint.equals(relay)) {
							prepareDecoder();
						}
					});
				}
			}
		});
		return installing;
	}

	/** Starts over: FFmpeg again if it is missing, every download and player afresh. */
	public synchronized void reconnect() {
		if (!connected) {
			// greet again from the start
			hellos = 0;
			ticksToProbe = 1;
			mismatchShown = false;
		}
		if (decoder == null) {
			installing = null;
			decoderError = null;
		}
		ScreenRegistry.INSTANCE.restartMedia();
		prepareDecoder();
	}

	public void send(byte kind, Writer writer) {
		if (!ClientPlayNetworking.canSend(CinemaPayload.TYPE)) {
			return;
		}
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeByte(kind);
			writer.write(out);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
		ClientPlayNetworking.send(new CinemaPayload(bytes.toByteArray()));
	}

	private boolean mismatchShown;

	private static void tellPlayer(String key) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null && !key.isEmpty()) {
			mc.player.sendSystemMessage(net.minecraft.network.chat.Component.translatable(key)
					.withStyle(net.minecraft.ChatFormatting.RED));
		}
	}

	private void reset() {
		RelayAuth.set("");
		RelayAuth.relay(null);
		mismatchShown = false;
		relay = null;
		connected = false;
		probesSent = 0;
		hellos = 0;
		clock.reset();
		DownloadPacing.INSTANCE.reset();
		ScreenRegistry.INSTANCE.clear();
	}

	/** What the connection is doing, for /cinemaclient diagnose. */
	public String diagnosis() {
		Minecraft mc = Minecraft.getInstance();
		boolean channel = mc.getConnection() != null && ClientPlayNetworking.canSend(CinemaPayload.TYPE);
		long seconds = joinedAt == 0 ? -1 : (System.nanoTime() - joinedAt) / 1_000_000_000L;
		return "joined " + seconds + " s ago; plugin channel " + (channel ? "registered" : "NOT registered")
				+ "; greetings sent " + hellos + "; " + (connected ? "connected, protocol " + Protocol.VERSION
				: "no answer yet") + "; relay " + (relay == null ? "not announced" : relay) + "; FFmpeg "
				+ (decoder != null ? "ready" : decoderError == null ? "pending" : decoderError);
	}

	public boolean isConnected() {
		return connected;
	}

	public Rights rights() {
		return rights;
	}

	public ClockSync clock() {
		return clock;
	}

	public URI relay() {
		return relay;
	}

	/** FFmpeg once it is installed, null before. */
	public Path decoder() {
		return decoder;
	}

	public String decoderError() {
		return decoderError;
	}

	@FunctionalInterface
	public interface Writer {
		void write(DataOutputStream out) throws IOException;
	}
}
