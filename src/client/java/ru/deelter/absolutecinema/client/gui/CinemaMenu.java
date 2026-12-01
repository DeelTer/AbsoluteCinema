package ru.deelter.absolutecinema.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import ru.deelter.absolutecinema.client.config.ClientConfig;
import ru.deelter.absolutecinema.client.net.ServerLink;
import ru.deelter.absolutecinema.client.screen.ClientScreen;
import ru.deelter.absolutecinema.client.screen.ScreenRegistry;
import ru.deelter.absolutecinema.sync.Phase;
import ru.deelter.absolutecinema.sync.Protocol;
import ru.deelter.absolutecinema.sync.Wire;

import java.util.List;
import java.util.UUID;

/**
 * The one menu of the mod. Opened on a screen (right click, or {@code /cinema} while looking at one) it controls
 * that screen: paste a link, play or queue it, pause, seek, loop, volume, and hide or remove it. Opened anywhere
 * else it puts up a new screen: your own one in front of you, or, for admins, a screen of the server on the block
 * you look at, flat or curved.
 */
public final class CinemaMenu extends Screen {

	private static final int WIDTH = 300;
	private static final int ROW = 24;
	private static final int ACCENT = 0xFFFFD700;
	private static final int TEXT = 0xFFC7B9A6;
	private static final float[] CURVES = {0F, 30F, 60F, 90F};
	private static final float[][] ASPECTS = {{16, 9}, {21, 9}, {4, 3}, {1, 1}};
	private static final String[] ASPECT_NAMES = {"16:9", "21:9", "4:3", "1:1"};

	private final ServerLink link;
	private final ClientScreen target;
	private EditBox linkBox;
	private EditBox nameBox;
	// create mode
	private boolean serverKind;
	private int curveIndex;
	private int aspectIndex;
	private float createWidth = 2.4F;
	private int rebuildIn = -1;

	public CinemaMenu(ServerLink link, ClientScreen target) {
		super(Component.translatable("absolutecinema.menu.title"));
		this.link = link;
		// a mirror's menu controls the screen it mirrors
		this.target = target == null ? null : ScreenRegistry.INSTANCE.content(target);
	}

	@Override
	protected void init() {
		int left = (width - WIDTH) / 2;
		int top = Math.max(20, height / 2 - 90);
		if (target != null) {
			initScreenMode(left, top + 30);
		} else {
			initCreateMode(left, top + 30);
		}
	}

	// controlling a screen

	private boolean mayControl() {
		ServerLink.Rights rights = link.rights();
		if (target.info.locked()) {
			return rights.admin();
		}
		if (target.info.personal()) {
			Minecraft mc = Minecraft.getInstance();
			return mc.player != null && mc.player.getUUID().equals(target.info.owner()) || rights.admin();
		}
		return rights.control() || rights.admin();
	}

	private boolean own() {
		Minecraft mc = Minecraft.getInstance();
		return target.info.personal() && mc.player != null && mc.player.getUUID().equals(target.info.owner());
	}

	private void initScreenMode(int left, int y) {
		boolean control = mayControl();
		// without rights a click starts a vote among those nearby, when the server allows votes
		boolean shared = control || link.rights().votes() && !target.info.personal() && !target.info.locked();
		boolean solo = target.solo != null;
		boolean media = target.media != null;
		ScreenRegistry registry = ScreenRegistry.INSTANCE;

		linkBox = new EditBox(font, left, y, WIDTH - 124, 20, Component.translatable("absolutecinema.menu.link"));
		linkBox.setMaxLength(2000);
		linkBox.setHint(Component.translatable("absolutecinema.menu.link_hint"));
		linkBox.active = shared;
		addRenderableWidget(linkBox);
		addRenderableWidget(Button.builder(Component.translatable("absolutecinema.menu.open"), b -> play(false))
				.bounds(left + WIDTH - 120, y, 58, 20)
				.tooltip(Tooltip.create(Component.translatable(control ? "absolutecinema.menu.open_tip"
						: "absolutecinema.menu.vote_tip"))).build()).active = shared;
		addRenderableWidget(Button.builder(Component.translatable("absolutecinema.menu.queue"), b -> play(true))
				.bounds(left + WIDTH - 58, y, 58, 20)
				.tooltip(Tooltip.create(Component.translatable("absolutecinema.menu.queue_tip"))).build())
				.active = shared && media;

		y += ROW;
		int quarter = (WIDTH - 12) / 4;
		boolean playing = solo ? !target.solo.paused()
				: target.phase == Phase.PLAYING || target.phase == Phase.LOADING;
		addRenderableWidget(Button.builder(Component.translatable(playing
						? "absolutecinema.menu.pause" : "absolutecinema.menu.resume"), b -> {
					if (solo) {
						registry.soloPause(target, playing);
						rebuildIn = 1;
					} else {
						control(playing ? Protocol.ACTION_PAUSE : Protocol.ACTION_RESUME, 0);
					}
				}).bounds(left, y, quarter, 20).build()).active = media && (solo || shared);
		// "Next" starts what is queued and gets out of the way, so you see it begin; with nothing queued it has
		// nothing to start and is off
		boolean queued = target.queueTotal > 0 || !target.queue.isEmpty();
		addRenderableWidget(Button.builder(Component.translatable("absolutecinema.menu.skip"), b -> {
					control(Protocol.ACTION_SKIP, 0);
					onClose();
				}).bounds(left + quarter + 4, y, quarter, 20)
				.tooltip(Tooltip.create(Component.translatable(queued
						? "absolutecinema.menu.skip_tip" : "absolutecinema.menu.skip_empty"))).build())
				.active = shared && media && !solo && queued;
		boolean loop = target.timeline.loop();
		addRenderableWidget(Button.builder(Component.translatable(loop
						? "absolutecinema.menu.loop_on" : "absolutecinema.menu.loop_off"),
				b -> {
					control(loop ? Protocol.ACTION_LOOP_OFF : Protocol.ACTION_LOOP_ON, 0);
					// show it at once; the server's timeline confirms a moment later
					var t = target.timeline;
					target.timeline = new ru.deelter.absolutecinema.sync.Timeline(t.anchorPositionNanos(),
							t.anchorServerNanos(), t.rate(), t.paused(), t.durationNanos(), !loop);
					rebuildIn = 1;
				})
				.bounds(left + (quarter + 4) * 2, y, quarter, 20).build()).active = control;
		addRenderableWidget(Button.builder(Component.translatable("absolutecinema.menu.clear"),
				b -> control(Protocol.ACTION_STOP, 0)).bounds(left + (quarter + 4) * 3, y, quarter, 20)
				.tooltip(Tooltip.create(Component.translatable("absolutecinema.menu.clear_tip"))).build())
				.active = shared && media && !solo;

		y += ROW;
		long duration = media ? target.media.durationNanos() : 0;
		if (duration > 0) {
			long position = target.player() != null ? target.player().position()
					: solo ? target.solo.positionAt(System.nanoTime()) : target.timeline.anchorPositionNanos();
			AbstractSliderButton seek = new AbstractSliderButton(left, y, WIDTH, 20, Component.empty(),
					Math.clamp((double) position / duration, 0.0, 1.0)) {
				{
					updateMessage();
				}

				@Override
				protected void updateMessage() {
					setMessage(Component.translatable(solo ? "absolutecinema.menu.seek_solo" : "absolutecinema.menu.seek",
							time((long) (value * duration)), time(duration)));
				}

				@Override
				protected void applyValue() {
					long to = (long) (value * duration);
					if (solo) {
						registry.soloSeek(target, to);
					} else {
						control(Protocol.ACTION_SEEK, to);
					}
				}
			};
			seek.active = solo || shared;
			addRenderableWidget(seek);
			y += ROW;
		}

		int half = (WIDTH - 4) / 2;
		addRenderableWidget(Button.builder(Component.translatable(solo
						? "absolutecinema.menu.rejoin" : "absolutecinema.menu.solo"), b -> {
					if (solo) {
						registry.rejoin(target);
					} else {
						registry.goSolo(target);
					}
					rebuildIn = 1;
				}).bounds(left, y, half, 20)
				.tooltip(Tooltip.create(Component.translatable(solo
						? "absolutecinema.menu.rejoin_tip" : "absolutecinema.menu.solo_tip"))).build())
				.active = media && !target.media.live();
		ClientConfig config = ClientConfig.get();
		String volumeKey = target.info.id().toString();
		addRenderableWidget(new AbstractSliderButton(left + half + 4, y, half, 20, Component.empty(),
				config.screenVolumes.getOrDefault(volumeKey, 100) / 300.0) {
			{
				updateMessage();
				setTooltip(Tooltip.create(Component.translatable("absolutecinema.menu.screen_volume_tip")));
			}

			@Override
			protected void updateMessage() {
				setMessage(Component.translatable("absolutecinema.menu.screen_volume", Math.round(value * 300)));
			}

			@Override
			protected void applyValue() {
				int percent = (int) Math.round(value * 300);
				if (percent == 100) {
					config.screenVolumes.remove(volumeKey);
				} else {
					config.screenVolumes.put(volumeKey, percent);
				}
				config.save();
			}
		});

		y += ROW;
		addRenderableWidget(Button.builder(Component.translatable(config.spatialAudio
						? "absolutecinema.menu.sound_spatial" : "absolutecinema.menu.sound_stereo"), b -> {
					config.spatialAudio = !config.spatialAudio;
					config.save();
					// mono for a sound from the screen, stereo for one that ignores where you stand: new players
					registry.restartPlayers();
					rebuildIn = 1;
				}).bounds(left, y, half, 20)
				.tooltip(Tooltip.create(Component.translatable("absolutecinema.config.spatial_audio.tip"))).build());
		addRenderableWidget(new AbstractSliderButton(left + half + 4, y, half, 20, Component.empty(),
				config.immersion / 100.0) {
			{
				updateMessage();
				setTooltip(Tooltip.create(Component.translatable("absolutecinema.config.immersion.tip")));
			}

			@Override
			protected void updateMessage() {
				setMessage(Component.translatable("absolutecinema.menu.immersion", Math.round(value * 100)));
			}

			@Override
			protected void applyValue() {
				config.immersion = (int) Math.round(value * 100);
				config.save();
			}
		});

		y += ROW;
		addRenderableWidget(Button.builder(Component.translatable("absolutecinema.menu.glow."
						+ config.audioGlow.name().toLowerCase(java.util.Locale.ROOT)), b -> {
					config.audioGlow = config.audioGlow.next();
					config.save();
					rebuildIn = 1;
				}).bounds(left, y, half, 20)
				.tooltip(Tooltip.create(Component.translatable("absolutecinema.menu.glow_tip"))).build());
		addRenderableWidget(Button.builder(Component.translatable(config.beatZoom
						? "absolutecinema.menu.beat_zoom_on" : "absolutecinema.menu.beat_zoom_off"), b -> {
					config.beatZoom = !config.beatZoom;
					config.save();
					rebuildIn = 1;
				}).bounds(left + half + 4, y, half, 20)
				.tooltip(Tooltip.create(Component.translatable("absolutecinema.menu.beat_zoom_tip"))).build());

		y += ROW;
		// the rhythm game, the same as /cinemaclient beatsaber: off -> chill -> normal -> hard -> off
		boolean playingGame = ru.deelter.absolutecinema.client.game.BeatSaber.on();
		var gameMode = ru.deelter.absolutecinema.client.game.BeatSaber.mode();
		Component gameLabel = playingGame
				? Component.translatable("absolutecinema.menu.rhythm_on", Component.translatable(
						"absolutecinema.beatsaber.mode." + gameMode.name().toLowerCase(java.util.Locale.ROOT)))
				: Component.translatable("absolutecinema.menu.rhythm_off");
		addRenderableWidget(Button.builder(gameLabel, b -> {
					var modes = ru.deelter.absolutecinema.client.game.BeatSaber.Mode.values();
					if (!ru.deelter.absolutecinema.client.game.BeatSaber.on()) {
						ru.deelter.absolutecinema.client.game.BeatSaber.play(modes[0]);
					} else if (ru.deelter.absolutecinema.client.game.BeatSaber.mode().ordinal() == modes.length - 1) {
						ru.deelter.absolutecinema.client.game.BeatSaber.play(null);
					} else {
						ru.deelter.absolutecinema.client.game.BeatSaber.play(
								modes[ru.deelter.absolutecinema.client.game.BeatSaber.mode().ordinal() + 1]);
					}
					rebuildIn = 1;
				}).bounds(left, y, WIDTH, 20)
				.tooltip(Tooltip.create(Component.translatable("absolutecinema.menu.rhythm_tip"))).build());

		y += ROW;
		if (target.info.personal() && !own() && target.info.goneAtNanos() > 0 && link.rights().ownScreens()) {
			addRenderableWidget(Button.builder(Component.translatable("absolutecinema.menu.claim"),
							b -> control(Protocol.ACTION_CLAIM, 0)).bounds(left, y, WIDTH, 20)
					.tooltip(Tooltip.create(Component.translatable("absolutecinema.menu.claim_tip"))).build());
			y += ROW;
		}
		initQueuePanel(left, control);
		if (own() || !target.info.personal() && link.rights().admin()) {
			addRenderableWidget(Button.builder(Component.translatable("absolutecinema.menu.remove"),
					b -> {
						control(Protocol.ACTION_REMOVE, 0);
						onClose();
					}).bounds(left, y, half, 20).build());
		}
		if (target.info.personal() && !own()) {
			UUID owner = target.info.owner();
			addRenderableWidget(Button.builder(Component.translatable("absolutecinema.menu.hide",
							target.info.ownerName()), b -> {
						config.hiddenOwners.add(owner.toString());
						config.save();
						registry.refreshHidden();
						onClose();
					}).bounds(left, y, half, 20)
					.tooltip(Tooltip.create(Component.translatable("absolutecinema.menu.hide_tip"))).build());
		}
		addRenderableWidget(Button.builder(Component.translatable("absolutecinema.menu.new_screen"),
				b -> Minecraft.getInstance().gui.setScreen(new CinemaMenu(link, null)))
				.bounds(left + half + 4, y, half, 20).build());
		setInitialFocus(linkBox);
	}


	// the queue, beside the menu

	private static final int QUEUE_WIDTH = 180;
	private static final int QUEUE_ROWS = 8;
	private static final int QUEUE_ROW = 22;
	private int queueX = -1;
	private int queueY;

	/** What comes next, one row each, with up, down and remove for those who control the screen. */
	private void initQueuePanel(int left, boolean control) {
		queueX = left + WIDTH + 12;
		if (queueX + QUEUE_WIDTH > width - 4) {
			queueX = left - QUEUE_WIDTH - 12;
		}
		if (queueX < 4) {
			// no room on either side
			queueX = -1;
			return;
		}
		queueY = Math.max(20, height / 2 - 90) + 30 + 24;
		List<String> queue = target.queue;
		UUID id = target.id();
		for (int i = 0; i < Math.min(queue.size(), QUEUE_ROWS) && control; i++) {
			int index = i;
			int y = queueY + i * QUEUE_ROW;
			int x = queueX + QUEUE_WIDTH - 48;
			addRenderableWidget(Button.builder(Component.literal("▲"), b -> editQueue(id, Protocol.QUEUE_MOVE, index,
					index - 1)).bounds(x, y, 16, 20).build()).active = i > 0;
			addRenderableWidget(Button.builder(Component.literal("▼"), b -> editQueue(id, Protocol.QUEUE_MOVE, index,
					index + 1)).bounds(x + 16, y, 16, 20).build()).active = i < queue.size() - 1;
			addRenderableWidget(Button.builder(Component.literal("✕"), b -> editQueue(id, Protocol.QUEUE_REMOVE, index,
					0)).bounds(x + 32, y, 16, 20).build());
		}
	}

	private void editQueue(UUID id, byte op, int index, int to) {
		// the revision shown goes along: the server acts only if the queue is still the one on screen
		int revision = target.queueRevision;
		link.send(Protocol.C_QUEUE, out -> {
			Wire.writeUuid(out, id);
			out.writeInt(revision);
			out.writeByte(op);
			out.writeInt(index);
			out.writeInt(to);
		});
	}

	private void drawQueue(GuiGraphicsExtractor graphics) {
		if (queueX < 0 || target == null) {
			return;
		}
		List<String> queue = target.queue;
		graphics.text(font, Component.translatable("absolutecinema.menu.queue_title"), queueX, queueY - 24, ACCENT);
		String now = target.media == null ? "" : "▶ " + target.media.title();
		if (!now.isEmpty()) {
			graphics.text(font, Component.literal(fit(now, QUEUE_WIDTH)), queueX, queueY - 12,
					TEXT);
		}
		if (queue.isEmpty()) {
			graphics.text(font, Component.translatable("absolutecinema.menu.queue_empty"), queueX, queueY + 6, TEXT);
			return;
		}
		int textWidth = QUEUE_WIDTH - 52;
		for (int i = 0; i < Math.min(queue.size(), QUEUE_ROWS); i++) {
			String label = (i + 1) + ". " + queue.get(i);
			graphics.text(font, Component.literal(fit(label, textWidth)), queueX,
					queueY + i * QUEUE_ROW + 6, 0xFFFFFFFF);
		}
		int total = Math.max(target.queueTotal, queue.size());
		if (total > QUEUE_ROWS) {
			graphics.text(font, Component.translatable("absolutecinema.menu.queue_more", total - QUEUE_ROWS),
					queueX, queueY + QUEUE_ROWS * QUEUE_ROW + 6, TEXT);
		}
	}

	private void play(boolean queue) {
		String value = linkBox.getValue().strip();
		if (value.isEmpty()) {
			return;
		}
		UUID id = target.id();
		link.send(Protocol.C_PLAY, out -> {
			Wire.writeUuid(out, id);
			out.writeBoolean(queue);
			out.writeUTF(value.length() > 2000 ? value.substring(0, 2000) : value);
		});
		onClose();
	}

	private void control(byte action, long argument) {
		UUID id = target.id();
		link.send(Protocol.C_CONTROL, out -> {
			Wire.writeUuid(out, id);
			out.writeByte(action);
			out.writeLong(argument);
		});
		if (action != Protocol.ACTION_SEEK) {
			// the buttons show the old state until the server answers: rebuild a moment later
			rebuildIn = 6;
		}
	}

	private void rebuild() {
		clearWidgets();
		init();
	}

	// creating a screen

	private void initCreateMode(int left, int y) {
		ServerLink.Rights rights = link.rights();
		serverKind = serverKind && rights.admin();
		int half = (WIDTH - 4) / 2;
		Button kind = Button.builder(kindLabel(), b -> {
					serverKind = !serverKind;
					rebuild();
				}).bounds(left, y, WIDTH, 20)
				.tooltip(Tooltip.create(Component.translatable(serverKind
						? "absolutecinema.menu.kind_server_tip" : "absolutecinema.menu.kind_own_tip"))).build();
		kind.active = rights.admin() && rights.ownScreens();
		addRenderableWidget(kind);

		y += ROW;
		addRenderableWidget(Button.builder(curveLabel(), b -> {
			curveIndex = (curveIndex + 1) % CURVES.length;
			b.setMessage(curveLabel());
		}).bounds(left, y, half, 20).build());
		addRenderableWidget(Button.builder(aspectLabel(), b -> {
			aspectIndex = (aspectIndex + 1) % ASPECTS.length;
			b.setMessage(aspectLabel());
		}).bounds(left + half + 4, y, half, 20).build());

		y += ROW;
		float max = serverKind ? 32F : 8F;
		createWidth = Math.min(createWidth, max);
		addRenderableWidget(new AbstractSliderButton(left, y, WIDTH, 20, Component.empty(),
				(createWidth - 1F) / (max - 1F)) {
			{
				updateMessage();
			}

			@Override
			protected void updateMessage() {
				setMessage(Component.translatable("absolutecinema.menu.width",
						String.format(java.util.Locale.ROOT, "%.1f", 1F + value * (max - 1F))));
			}

			@Override
			protected void applyValue() {
				createWidth = (float) (1F + value * (max - 1F));
			}
		});

		y += ROW;
		if (serverKind) {
			nameBox = new EditBox(font, left, y, WIDTH, 20, Component.translatable("absolutecinema.menu.name"));
			nameBox.setMaxLength(32);
			nameBox.setHint(Component.translatable("absolutecinema.menu.name_hint"));
			addRenderableWidget(nameBox);
			y += ROW;
		} else {
			nameBox = null;
		}

		linkBox = new EditBox(font, left, y, WIDTH, 20, Component.translatable("absolutecinema.menu.link"));
		linkBox.setMaxLength(2000);
		linkBox.setHint(Component.translatable("absolutecinema.menu.link_now_or_later"));
		addRenderableWidget(linkBox);
		y += ROW;

		addRenderableWidget(Button.builder(Component.translatable("absolutecinema.menu.create"), b -> create())
				.bounds(left, y, WIDTH, 20).build()).active = serverKind ? rights.admin() : rights.ownScreens();

		ClientConfig config = ClientConfig.get();
		if (!config.hiddenOwners.isEmpty()) {
			y += ROW;
			addRenderableWidget(Button.builder(Component.translatable("absolutecinema.menu.unhide",
					config.hiddenOwners.size()), b -> {
				config.hiddenOwners.clear();
				config.save();
				ScreenRegistry.INSTANCE.refreshHidden();
				b.active = false;
			}).bounds(left, y, WIDTH, 20).build());
		}
	}

	private Component kindLabel() {
		return Component.translatable(serverKind ? "absolutecinema.menu.kind_server" : "absolutecinema.menu.kind_own");
	}

	private Component curveLabel() {
		float curve = CURVES[curveIndex];
		return curve == 0F ? Component.translatable("absolutecinema.menu.flat")
				: Component.translatable("absolutecinema.menu.curved", (int) curve);
	}

	private Component aspectLabel() {
		return Component.translatable("absolutecinema.menu.aspect", ASPECT_NAMES[aspectIndex]);
	}

	private void create() {
		float width = createWidth;
		float height = width * ASPECTS[aspectIndex][1] / ASPECTS[aspectIndex][0];
		float curve = CURVES[curveIndex];
		byte kind = serverKind ? Protocol.CREATE_SERVER : Protocol.CREATE_OWN;
		String name = nameBox == null ? "" : nameBox.getValue().strip();
		String typed = linkBox == null ? "" : linkBox.getValue().strip();
		String source = typed.length() > 2000 ? typed.substring(0, 2000) : typed;
		link.send(Protocol.C_CREATE, out -> {
			out.writeByte(kind);
			out.writeFloat(width);
			out.writeFloat(height);
			out.writeFloat(curve);
			Wire.writeString(out, name);
			out.writeUTF(source);
		});
		onClose();
	}

	// drawing

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractRenderState(graphics, mouseX, mouseY, delta);
		int top = Math.max(20, height / 2 - 90);
		if (target == null) {
			graphics.centeredText(font, Component.translatable("absolutecinema.menu.create_title"), width / 2, top,
					ACCENT);
			graphics.centeredText(font, Component.translatable(serverKind
					? "absolutecinema.menu.kind_server_tip" : "absolutecinema.menu.kind_own_tip"), width / 2, top + 12,
					TEXT);
			return;
		}
		Component owner = target.info.personal()
				? Component.translatable("absolutecinema.menu.owner_player", target.info.ownerName())
				: Component.translatable("absolutecinema.menu.owner_server");
		if (target.info.locked()) {
			owner = Component.translatable("absolutecinema.menu.locked");
		}
		drawQueue(graphics);
		graphics.centeredText(font, Component.literal(target.info.name()), width / 2, top, ACCENT);
		String playing = target.media == null ? "" : (target.media.live() ? "● " : "") + target.media.title()
				+ (target.media.artist().isBlank() ? "" : " — " + target.media.artist());
		graphics.centeredText(font, playing.isEmpty() ? owner
				: Component.literal(fit(playing, WIDTH - 20)), width / 2, top + 12, TEXT);
	}

	/** Cut to {@code pixels} wide with an ellipsis: long titles, wide CJK glyphs, whatever a video is called. */
	private String fit(String text, int pixels) {
		if (font.width(text) <= pixels) {
			return text;
		}
		return font.plainSubstrByWidth(text, pixels - font.width("…")).stripTrailing() + "…";
	}

	/** Everything the buttons show: when it changes, the menu is rebuilt with the new state. */
	private String state() {
		if (target == null) {
			return "create";
		}
		ru.deelter.absolutecinema.sync.Timeline t = target.timeline;
		return target.generation + "|" + target.phase + "|" + t.paused() + "|" + t.loop() + "|"
				+ (target.solo != null) + "|" + (target.solo != null && target.solo.paused()) + "|"
				+ (target.media != null) + "|" + target.info.locked() + "|" + link.rights()  + "|" + target.queueRevision
				+ "|" + target.info.goneAtNanos() + "|" + target.info.owner();
	}

	private String shownState;

	@Override
	public void tick() {
		super.tick();
		if (target != null && ScreenRegistry.INSTANCE.get(target.id()) == null) {
			// the screen went away while the menu was open
			onClose();
			return;
		}
		String now = state();
		if (shownState == null) {
			shownState = now;
		} else if (!now.equals(shownState)) {
			// the server answered (or something else changed it): show the new state
			shownState = now;
			rebuildIn = 1;
		}
		if (rebuildIn > 0 && --rebuildIn == 0) {
			String typed = linkBox == null ? "" : linkBox.getValue();
			rebuild();
			if (linkBox != null) {
				linkBox.setValue(typed);
			}
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private static String time(long nanos) {
		long total = Math.max(0, nanos / 1_000_000_000L);
		return total >= 3600 ? "%d:%02d:%02d".formatted(total / 3600, total / 60 % 60, total % 60)
				: "%d:%02d".formatted(total / 60, total % 60);
	}
}
