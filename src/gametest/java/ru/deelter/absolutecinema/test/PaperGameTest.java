package ru.deelter.absolutecinema.test;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import ru.deelter.absolutecinema.client.AbsoluteCinemaClient;
import ru.deelter.absolutecinema.client.media.MediaPlayer;
import ru.deelter.absolutecinema.client.screen.ClientScreen;
import ru.deelter.absolutecinema.client.screen.ScreenRegistry;
import ru.deelter.absolutecinema.sync.Phase;
import ru.deelter.absolutecinema.sync.Protocol;
import ru.deelter.absolutecinema.sync.Wire;

import java.util.function.Predicate;

/**
 * The whole thing against a real Paper with the plugin: connect, put up a screen, play a real video, check it
 * plays in step with the server, pause, seek, open an own screen from the menu's message, remove both, leave, and
 * check nothing plays any more. Screenshots of each step go to the run folder's screenshots.
 * <p>
 * Run: {@code gradlew runClientGameTest -PpaperAddress=127.0.0.1:25599} with the Paper of {@code :plugin:runServer}.
 */
public final class PaperGameTest implements FabricClientGameTest {

	private static final String VIDEO = System.getProperty("cinema.test.video", "jNQXAC9IVRw");
	private static final int SECOND = 20;

	@Override
	public void runTest(ClientGameTestContext context) {
		String address = System.getProperty("cinema.test.paper");
		if (address == null) {
			throw new IllegalStateException("Supply -PpaperAddress=host:port for the Paper integration test");
		}
		context.runOnClient(mc -> ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(address),
				new ServerData("AbsoluteCinema test", address, ServerData.Type.OTHER), false, null));
		try {
			step("handshake, clock, relay, FFmpeg");
			context.waitFor(mc -> mc.player != null && AbsoluteCinemaClient.link().isConnected()
					&& AbsoluteCinemaClient.link().clock().isReady() && AbsoluteCinemaClient.link().relay() != null
					&& AbsoluteCinemaClient.link().decoder() != null, 120 * SECOND);
			log("rtt " + AbsoluteCinemaClient.link().clock().rttNanos() / 1_000_000 + " ms, decoder "
					+ AbsoluteCinemaClient.link().decoder());
			String live = System.getProperty("cinema.test.live");
			if (live != null) {
				liveScenario(context, live);
				return;
			}
			if (System.getProperty("cinema.test.focus") != null) {
				focusScenario(context);
				return;
			}
			String dub = System.getProperty("cinema.test.dub");
			if (dub != null) {
				dubScenario(context, dub);
				return;
			}
			String links = System.getProperty("cinema.test.links");
			if (links != null) {
				linksScenario(context, links.split(","));
				return;
			}

			step("build a wall and a screen on it");
			command(context, "gamerule doDaylightCycle false");
			command(context, "time set noon");
			command(context, "fill -6 -60 -6 6 -52 -6 minecraft:smooth_stone");
			command(context, "tp @s 0 -60 0 180 0");
			context.waitTicks(SECOND);
			command(context, "cinema screen remove e2e");
			context.waitTicks(10);
			command(context, "cinema screen create e2e 4 2.25");
			ClientScreen screen = waitScreen(context, s -> "e2e".equals(s.info.name()), 10 * SECOND, "screen e2e");
			context.takeScreenshot("cinema-1-created");

			step("play " + VIDEO);
			command(context, "cinema play e2e " + VIDEO);
			context.waitFor(mc -> screen.media != null, 180 * SECOND);
			log("media " + screen.media);
			context.waitFor(mc -> screen.phase == Phase.PLAYING && screen.player() != null
					&& screen.player().position() > 3_000_000_000L, 90 * SECOND);
			context.takeScreenshot("cinema-2-playing");

			step("immersion darkens the world");
			java.nio.file.Path normal = context.takeScreenshot("cinema-immersion-0");
			context.runOnClient(mc -> ru.deelter.absolutecinema.client.config.ClientConfig.get().immersion = 100);
			context.waitTicks(2 * SECOND);
			java.nio.file.Path immersed = context.takeScreenshot("cinema-immersion-100");
			context.runOnClient(mc -> ru.deelter.absolutecinema.client.config.ClientConfig.get().immersion = 0);
			double before = brightness(normal);
			double after = brightness(immersed);
			log("world brightness " + Math.round(before) + " -> " + Math.round(after) + " at 100 % immersion");
			if (after > before * 0.8) {
				throw new AssertionError("immersion did not darken the world: " + before + " -> " + after);
			}
			context.waitTicks(2 * SECOND);

			step("beat zoom");
			context.runOnClient(mc -> ru.deelter.absolutecinema.client.config.ClientConfig.get().beatZoom = true);
			float[] fov = {Float.MAX_VALUE, 0F};
			int[] beats = {0};
			float[] lastBeat = {0F};
			for (int i = 0; i < 100; i++) {
				context.waitTicks(1);
				context.runOnClient(mc -> {
					float f = mc.gameRenderer.mainCamera().getFov();
					fov[0] = Math.min(fov[0], f);
					fov[1] = Math.max(fov[1], f);
					if (screen.beat > 0.39F && lastBeat[0] <= 0.39F) {
						beats[0]++;
					}
					lastBeat[0] = screen.beat;
				});
			}
			context.runOnClient(mc -> ru.deelter.absolutecinema.client.config.ClientConfig.get().beatZoom = false);
			context.runOnClient(mc -> ru.deelter.absolutecinema.client.config.ClientConfig.get().audioGlow =
					ru.deelter.absolutecinema.client.config.ClientConfig.AudioGlow.DANCE);
			try {
				context.waitFor(mc -> screen.beat > 0.6F, 10 * SECOND);
			} catch (RuntimeException ignored) {
				// no strong beat in time: the picture shows what there is
			}
			context.waitTicks(2);
			context.takeScreenshot("cinema-dance-floor");
			context.runOnClient(mc -> ru.deelter.absolutecinema.client.config.ClientConfig.get().audioGlow =
					ru.deelter.absolutecinema.client.config.ClientConfig.AudioGlow.GLOW);
			log("over 5 s: " + beats[0] + " beats, fov " + fov[0] + " .. " + fov[1]);

			step("beat saber");
			context.runOnClient(mc -> ru.deelter.absolutecinema.client.game.BeatSaber.toggle());
			int most = 0;
			for (int i = 0; i < 6; i++) {
				context.waitTicks(10);
				String state = context.computeOnClient(mc -> ru.deelter.absolutecinema.client.game.BeatSaber.state());
				most = Math.max(most, Integer.parseInt(state.substring(0, state.indexOf(' '))));
				log("beat saber: " + state);
			}
			context.takeScreenshot("cinema-beatsaber");
			context.runOnClient(mc -> ru.deelter.absolutecinema.client.game.BeatSaber.toggle());
			if (most > ru.deelter.absolutecinema.client.game.BeatSaber.MAX_NOTES) {
				throw new AssertionError("beat saber spams: " + most + " blocks at once");
			}

			context.runOnClient(mc -> ru.deelter.absolutecinema.client.config.ClientConfig.get().debug = true);
			step("in step with the server");
			long worst = 0;
			for (int i = 0; i < Integer.getInteger("cinema.test.samples", 5); i++) {
				context.waitTicks(SECOND);
				long drift = context.computeOnClient(mc -> drift(screen));
				log("drift " + drift / 1_000_000 + " ms, download "
						+ Math.round(screen.download().progress() * 100) + "%, rtt "
						+ AbsoluteCinemaClient.link().clock().rttNanos() / 1_000_000 + " ms, sound level "
						+ Math.round(screen.player().level() * 100) + "%, glow " + Math.round(screen.glowLevel * 100) + "%");
				worst = Math.max(worst, Math.abs(drift));
			}
			if (worst > 400_000_000L) {
				throw new AssertionError("drift " + worst / 1_000_000 + " ms");
			}

			step("pause and resume");
			command(context, "cinema pause e2e");
			context.waitFor(mc -> screen.phase == Phase.PAUSED, 10 * SECOND);
			long paused = context.computeOnClient(mc -> screen.player().position());
			context.waitTicks(2 * SECOND);
			long later = context.computeOnClient(mc -> screen.player().position());
			log("paused at " + paused / 1_000_000 + " ms, 2 s later " + later / 1_000_000 + " ms");
			if (Math.abs(later - paused) > 200_000_000L) {
				throw new AssertionError("still moving while paused");
			}
			queueScenario(context, screen);
			command(context, "cinema resume e2e");
			context.waitFor(mc -> screen.phase == Phase.PLAYING, 10 * SECOND);

			step("menu");
			context.runOnClient(mc -> mc.gui.setScreen(new ru.deelter.absolutecinema.client.gui.CinemaMenu(
					AbsoluteCinemaClient.link(), screen)));
			context.waitTicks(10);
			context.takeScreenshot("cinema-menu");
			context.runOnClient(mc -> mc.gui.setScreen(null));
			context.waitTicks(5);

			step("seek to 0:12");
			command(context, "cinema seek e2e 12");
			context.waitFor(mc -> Math.abs(screen.player().position() - 12_500_000_000L) < 1_500_000_000L, 20 * SECOND);
			context.waitTicks(2 * SECOND);
			log("after seek drift " + context.computeOnClient(mc -> drift(screen)) / 1_000_000 + " ms");
			context.takeScreenshot("cinema-3-seeked");

			step("own screen with a link, from the menu message");
			context.runOnClient(mc -> AbsoluteCinemaClient.link().send(Protocol.C_CREATE, out -> {
				out.writeByte(Protocol.CREATE_OWN);
				out.writeFloat(1.6F);
				out.writeFloat(0.9F);
				out.writeFloat(30F);
				Wire.writeString(out, "");
				out.writeUTF(VIDEO);
			}));
			ClientScreen own = waitScreen(context, s -> s.info.personal(), 10 * SECOND, "own screen");
			context.waitFor(mc -> own.media != null && own.player() != null, 60 * SECOND);
			context.waitTicks(3 * SECOND);
			context.takeScreenshot("cinema-4-own");

			step("an older client's hello");
			// as a protocol 5 mod would greet: the server must refuse it and say so, the link stays as it is
			context.runOnClient(mc -> AbsoluteCinemaClient.link().send(Protocol.C_HELLO,
					out -> out.writeInt(Protocol.VERSION - 1)));
			context.waitTicks(SECOND);
			if (!AbsoluteCinemaClient.link().isConnected()) {
				throw new AssertionError("an old hello broke the link");
			}

			step("a screen placed by command can't be removed from the menu");
			context.runOnClient(mc -> AbsoluteCinemaClient.link().send(Protocol.C_CONTROL, out -> {
				Wire.writeUuid(out, screen.id());
				out.writeByte(Protocol.ACTION_REMOVE);
				out.writeLong(0);
			}));
			context.waitTicks(SECOND);
			if (ScreenRegistry.INSTANCE.get(screen.id()) == null) {
				throw new AssertionError("the menu removed a screen placed by command");
			}
			log("still there after a remove from the menu");

			step("remove both");
			command(context, "cinema screen remove e2e");
			context.runOnClient(mc -> AbsoluteCinemaClient.link().send(Protocol.C_CONTROL, out -> {
				Wire.writeUuid(out, own.id());
				out.writeByte(Protocol.ACTION_REMOVE);
				out.writeLong(0);
			}));
			context.waitFor(mc -> ScreenRegistry.INSTANCE.get(screen.id()) == null
					&& ScreenRegistry.INSTANCE.get(own.id()) == null, 10 * SECOND);
			context.waitTicks(SECOND);
			log("after removal: audio outputs " + MediaPlayer.activeOutputs() + ", ffmpeg " + ffmpegCount());
		} finally {
			context.runOnClient(mc -> mc.disconnectFromWorld(Component.empty()));
			context.setScreen(TitleScreen::new);
		}
		step("nothing plays after leaving");
		context.waitTicks(3 * SECOND);
		int outputs = MediaPlayer.activeOutputs();
		long processes = ffmpegCount();
		log("after leaving: audio outputs " + outputs + ", ffmpeg " + processes);
		if (outputs != 0 || processes != 0) {
			throw new AssertionError("still playing after leaving: " + outputs + " outputs, " + processes + " ffmpeg");
		}
		step("done");
	}

	/** A live stream from a link: the server relays it, the client plays the relay's playlist and moves on. */
	private static void liveScenario(ClientGameTestContext context, String link) {
		step("live stream " + link);
		command(context, "tp @s 0 -60 0 180 0");
		command(context, "fill -6 -60 -6 6 -52 -6 minecraft:smooth_stone");
		command(context, "cinema screen remove live");
		context.waitTicks(10);
		command(context, "cinema screen create live 4 2.25");
		ClientScreen screen = waitScreen(context, s -> "live".equals(s.info.name()), 10 * SECOND, "screen live");
		command(context, "cinema play live " + link);
		context.waitFor(mc -> screen.media != null, 180 * SECOND);
		log("media " + screen.media);
		if (!screen.media.live()) {
			throw new AssertionError("not taken as a live stream: " + screen.media);
		}
		context.waitFor(mc -> screen.phase == Phase.PLAYING && screen.player() != null
				&& screen.player().position() > 0, 90 * SECOND);
		long first = context.computeOnClient(mc -> screen.player().position());
		context.waitTicks(6 * SECOND);
		long later = context.computeOnClient(mc -> screen.player().position());
		log("live position " + first / 1_000_000 + " -> " + later / 1_000_000 + " ms, error "
				+ context.computeOnClient(mc -> String.valueOf(screen.player().error())));
		context.takeScreenshot("cinema-live");
		if (later - first < 3_000_000_000L) {
			throw new AssertionError("the live stream does not play: " + first + " -> " + later);
		}
		command(context, "cinema screen remove live");
		context.waitTicks(SECOND);
	}

	/** Two screens side by side: the one looked at keeps its sound, the other gets quieter, silent with immersion. */
	private static void focusScenario(ClientGameTestContext context) {
		step("look at one of two screens");
		var config = ru.deelter.absolutecinema.client.config.ClientConfig.get();
		command(context, "tp @s 0 -60 0 180 0");
		command(context, "fill -12 -60 -6 12 -52 -6 minecraft:smooth_stone");
		command(context, "cinema screen remove left");
		command(context, "cinema screen remove right");
		context.waitTicks(10);
		command(context, "tp @s -4 -58 -4 180 0");
		command(context, "cinema screen create left 2 1.125");
		command(context, "tp @s 4 -58 -4 180 0");
		command(context, "cinema screen create right 2 1.125");
		ClientScreen left = waitScreen(context, s -> "left".equals(s.info.name()), 10 * SECOND, "screen left");
		ClientScreen right = waitScreen(context, s -> "right".equals(s.info.name()), 10 * SECOND, "screen right");
		command(context, "cinema play left " + VIDEO);
		command(context, "cinema play right " + VIDEO);
		context.waitFor(mc -> left.phase == Phase.PLAYING && right.phase == Phase.PLAYING, 180 * SECOND);
		// stand between them and look at the left one
		command(context, "tp @s 0 -59 0 180 0");
		context.waitTicks(5);
		context.runOnClient(mc -> mc.player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
				left.center()));
		context.waitTicks(2 * SECOND);
		float[] ducks = context.computeOnClient(mc -> new float[]{left.duck(), right.duck()});
		log("looking at the left one: left " + ducks[0] + ", right " + ducks[1]);
		if (ducks[0] < 0.99F || Math.abs(ducks[1] - (1F - config.focusQuieter / 100F)) > 0.02F) {
			throw new AssertionError("the other screen is not quieter: " + ducks[0] + " / " + ducks[1]);
		}
		context.runOnClient(mc -> mc.player.setXRot(80F));
		context.waitTicks(SECOND);
		if (context.computeOnClient(mc -> right.duck()) > 0.5F) {
			throw new AssertionError("looking away let go of the screen");
		}
		step("immersion silences the other");
		context.runOnClient(mc -> config.immersion = 100);
		context.waitTicks(3 * SECOND);
		float silent = context.computeOnClient(mc -> right.duck());
		log("with immersion 100 %: right " + silent);
		context.runOnClient(mc -> config.immersion = 0);
		if (silent > 0.01F) {
			throw new AssertionError("immersion does not silence the other screen: " + silent);
		}
		command(context, "cinema screen remove left");
		command(context, "cinema screen remove right");
		context.waitTicks(SECOND);
	}

	/** A video dubbed into several languages: the player hears Russian, then the original once asked for it. */
	private static void dubScenario(ClientGameTestContext context, String link) {
		step("dubbed video " + link);
		var config = ru.deelter.absolutecinema.client.config.ClientConfig.get();
		context.runOnClient(mc -> config.audioLanguage = "ru");
		command(context, "tp @s 0 -60 0 180 0");
		command(context, "fill -6 -60 -6 6 -52 -6 minecraft:smooth_stone");
		command(context, "cinema screen remove dub");
		context.waitTicks(10);
		command(context, "cinema screen create dub 4 2.25");
		ClientScreen screen = waitScreen(context, s -> "dub".equals(s.info.name()), 10 * SECOND, "screen dub");
		command(context, "cinema play dub " + link);
		context.waitFor(mc -> screen.media != null, 600 * SECOND);
		log("media " + screen.media);
		if (!screen.media.tracks().contains("ru")) {
			throw new AssertionError("no Russian sound offered: " + screen.media.language() + " " + screen.media.tracks());
		}
		context.waitFor(mc -> screen.phase == Phase.PLAYING && screen.player() != null && "ru".equals(screen.audioTrack())
				&& screen.player().position() > 3_000_000_000L && screen.player().error() == null, 120 * SECOND);
		long level = 0;
		for (int i = 0; i < 40; i++) {
			context.waitTicks(2);
			level += Math.round(context.computeOnClient(mc -> screen.player().level()) * 100);
		}
		float fetched = context.computeOnClient(mc -> screen.audioDownload().progress());
		log("Russian sound plays at " + screen.player().position() / 1_000_000 + " ms, loudness " + level
				+ ", its file " + Math.round(fetched * 100) + " % here");
		// the test client's sound is muted (loudness reads 0 in every scenario): that the file comes in is the proof
		if (fetched <= 0 || screen.audioDownload().failed()) {
			throw new AssertionError("the Russian sound is not downloaded: " + screen.audioDownload().error());
		}
		context.takeScreenshot("cinema-dub-ru");

		step("back to the original");
		context.runOnClient(mc -> config.audioLanguage = "original");
		context.waitFor(mc -> screen.audioTrack() == null && screen.player() != null
				&& screen.player().position() > 5_000_000_000L, 60 * SECOND);
		long before = context.computeOnClient(mc -> screen.player().position());
		context.waitTicks(3 * SECOND);
		long after = context.computeOnClient(mc -> screen.player().position());
		log("original sound: " + before / 1_000_000 + " -> " + after / 1_000_000 + " ms");
		if (after - before < 2_000_000_000L) {
			throw new AssertionError("does not play after switching back");
		}
		context.runOnClient(mc -> config.audioLanguage = "auto");
		command(context, "cinema screen remove dub");
		context.waitTicks(SECOND);
	}

	/** Each link in turn on one screen: it must import, show a picture and play a few seconds. */
	private static void linksScenario(ClientGameTestContext context, String[] links) {
		command(context, "tp @s 0 -60 0 180 0");
		command(context, "fill -6 -60 -6 6 -52 -6 minecraft:smooth_stone");
		command(context, "cinema screen remove links");
		context.waitTicks(10);
		command(context, "cinema screen create links 4 2.25");
		ClientScreen screen = waitScreen(context, s -> "links".equals(s.info.name()), 10 * SECOND, "screen links");
		int index = 0;
		for (String link : links) {
			step("link " + link);
			Object before = screen.media;
			command(context, "cinema play links " + link.strip());
			context.waitFor(mc -> screen.media != null && screen.media != before, 240 * SECOND);
			log("media " + screen.media);
			context.waitFor(mc -> screen.phase == Phase.PLAYING && screen.player() != null
					&& screen.player().position() > 2_000_000_000L, 90 * SECOND);
			context.takeScreenshot("cinema-link-" + index++);
		}
		command(context, "cinema screen remove links");
		context.waitTicks(SECOND);
	}

	private static ClientScreen waitScreen(ClientGameTestContext context, Predicate<ClientScreen> which, int ticks,
	                                       String what) {
		context.waitFor(mc -> find(which) != null, ticks);
		ClientScreen screen = find(which);
		if (screen == null) {
			throw new AssertionError("no " + what);
		}
		return screen;
	}

	private static ClientScreen find(Predicate<ClientScreen> which) {
		for (ClientScreen screen : ScreenRegistry.INSTANCE.screens()) {
			if (which.test(screen)) {
				return screen;
			}
		}
		return null;
	}

	/**
	 * The queue over the real Paper connection: duplicates, stale and concurrent edits by revision, a reorder, and
	 * a hundred long Cyrillic entries that only fit the message in part (the client must show the same as Paper).
	 * Looping is on, so nothing queued here ever starts or gets fetched ahead.
	 */
	private static void queueScenario(ClientGameTestContext context, ClientScreen screen) {
		step("queue: duplicates, stale and concurrent edits");
		command(context, "cinema loop e2e true");
		for (int i = 0; i < 3; i++) {
			enqueue(context, screen, "одинаковое название");
		}
		context.waitFor(mc -> screen.queueTotal == 3, 10 * SECOND);
		int revision = screen.queueRevision;
		queueEdit(context, screen, revision, Protocol.QUEUE_REMOVE, 1, 0);
		context.waitFor(mc -> screen.queueTotal == 2, 10 * SECOND);
		// the same click again, on the revision that is gone now: nothing may change
		int current = screen.queueRevision;
		queueEdit(context, screen, revision, Protocol.QUEUE_REMOVE, 0, 0);
		context.waitTicks(10);
		if (screen.queueTotal != 2 || screen.queueRevision != current) {
			throw new AssertionError("a stale edit changed the queue: " + screen.queueTotal);
		}
		// two controllers clicking at once on the same revision: only the first one counts
		queueEdit(context, screen, current, Protocol.QUEUE_REMOVE, 0, 0);
		queueEdit(context, screen, current, Protocol.QUEUE_REMOVE, 0, 0);
		context.waitTicks(10);
		if (screen.queueTotal != 1) {
			throw new AssertionError("concurrent edits removed " + (2 - screen.queueTotal));
		}
		log("duplicates, stale and concurrent edits: ok, revision " + screen.queueRevision);

		step("queue: reorder");
		enqueue(context, screen, "второй");
		enqueue(context, screen, "третий");
		context.waitFor(mc -> screen.queueTotal == 3, 10 * SECOND);
		queueEdit(context, screen, screen.queueRevision, Protocol.QUEUE_MOVE, 2, 0);
		context.waitFor(mc -> screen.queue.getFirst().equals("третий"), 10 * SECOND);
		log("order after moving the last to the top: " + screen.queue);
		for (int i = 0; i < 3; i++) {
			int seen = screen.queueRevision;
			queueEdit(context, screen, seen, Protocol.QUEUE_REMOVE, 0, 0);
			context.waitFor(mc -> screen.queueRevision != seen, 10 * SECOND);
		}

		playlistScenario(context, screen, "YouTube mix",
				"https://www.youtube.com/watch?v=6Wvda9AkDnM&list=RD6Wvda9AkDnM&start_radio=1");
		playlistScenario(context, screen, "SoundCloud set",
				"https://soundcloud.com/taimskvier-scmusic/sets/molodost-154520697?si=112022986a694a42895fcbfa9cae7946");

		step("queue: a hundred long Cyrillic titles");
		java.util.List<String> expected = new java.util.ArrayList<>();
		for (int i = 0; i < 100; i++) {
			String entry = "Очень длинное русское название ролика номер " + i
					+ ", чтобы очередь не поместилась в одно маленькое сообщение и пришлось резать";
			expected.add(entry.length() > 100 ? entry.substring(0, 100) + "…" : entry);
			enqueue(context, screen, entry);
			if (i % 10 == 9) {
				// under the server's limit of messages a second
				context.waitTicks(8);
			}
		}
		context.waitFor(mc -> screen.queueTotal == 100, 20 * SECOND);
		java.util.List<String> shown = screen.queue;
		for (int i = 0; i < shown.size(); i++) {
			if (!shown.get(i).equals(expected.get(i))) {
				throw new AssertionError("entry " + i + " differs: " + shown.get(i));
			}
		}
		log("client shows " + shown.size() + " of " + screen.queueTotal + " entries, all as the server labels them");
		if (shown.size() < 8) {
			throw new AssertionError("too few entries shown: " + shown.size());
		}
	}

	/** A playlist link queues its videos, labelled with their titles at once; then the queue is emptied again. */
	private static void playlistScenario(ClientGameTestContext context, ClientScreen screen, String name, String link) {
		step("queue: " + name);
		enqueue(context, screen, link);
		context.waitFor(mc -> screen.queueTotal >= 3, 120 * SECOND);
		context.waitTicks(10);
		String first = screen.queue.getFirst();
		log(name + ": " + screen.queueTotal + " queued, first \"" + first + "\"");
		if (first.contains(".com/") || first.startsWith("youtu.be")) {
			throw new AssertionError(name + " queued links without titles: " + first);
		}
		for (int i = 0; i < 120 && screen.queueTotal > 0; i++) {
			int seen = screen.queueRevision;
			queueEdit(context, screen, seen, Protocol.QUEUE_REMOVE, 0, 0);
			context.waitFor(mc -> screen.queueRevision != seen, 10 * SECOND);
		}
	}

	private static void enqueue(ClientGameTestContext context, ClientScreen screen, String text) {
		context.runOnClient(mc -> AbsoluteCinemaClient.link().send(Protocol.C_PLAY, out -> {
			Wire.writeUuid(out, screen.id());
			out.writeBoolean(true);
			out.writeUTF(text);
		}));
	}

	private static void queueEdit(ClientGameTestContext context, ClientScreen screen, int revision, byte op, int index,
	                              int to) {
		context.runOnClient(mc -> AbsoluteCinemaClient.link().send(Protocol.C_QUEUE, out -> {
			Wire.writeUuid(out, screen.id());
			out.writeInt(revision);
			out.writeByte(op);
			out.writeInt(index);
			out.writeInt(to);
		}));
	}

	/** Mean brightness of the left and right fifths of a screenshot: the world beside the screen, not the picture. */
	private static double brightness(java.nio.file.Path file) {
		try {
			java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(file.toFile());
			long sum = 0;
			long count = 0;
			int band = image.getWidth() / 5;
			for (int y = 0; y < image.getHeight(); y += 4) {
				for (int x = 0; x < image.getWidth(); x += 4) {
					if (x > band && x < image.getWidth() - band) {
						continue;
					}
					int rgb = image.getRGB(x, y);
					sum += ((rgb >> 16) & 0xFF) + ((rgb >> 8) & 0xFF) + (rgb & 0xFF);
					count += 3;
				}
			}
			return (double) sum / Math.max(1, count);
		} catch (java.io.IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	private static long drift(ClientScreen screen) {
		var clock = AbsoluteCinemaClient.link().clock();
		return screen.timeline.positionAt(clock.toServer(System.nanoTime())) - screen.player().position();
	}

	private static long ffmpegCount() {
		return ProcessHandle.current().descendants()
				.filter(p -> p.info().command().map(c -> c.toLowerCase().contains("ffmpeg")).orElse(false))
				.count();
	}

	private static void command(ClientGameTestContext context, String command) {
		context.runOnClient(mc -> mc.getConnection().sendCommand(command));
		context.waitTicks(4);
	}

	private static void step(String name) {
		System.out.println("[cinema-e2e] ==== " + name);
	}

	private static void log(String line) {
		System.out.println("[cinema-e2e] " + line);
	}
}
