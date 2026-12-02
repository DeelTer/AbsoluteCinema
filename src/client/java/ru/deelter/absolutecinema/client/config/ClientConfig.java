package ru.deelter.absolutecinema.client.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.sync.DriftCorrector;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Settings of the player, in {@code config/absolutecinema.json}. Every field has a safe default. */
public final class ClientConfig {

	public enum TimelineMode {
		/** Under any screen you hear. */
		NEAR,
		/** Only while looking at a screen. */
		LOOKING,
		OFF
	}

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("absolutecinema.json");
	private static ClientConfig current = load();

	/** Play anything at all. Off: screens show what plays, without picture or sound. */
	public boolean playback = true;
	/** 0..500 % on top of the game's Jukebox/Note Blocks volume. */
	public int volume = 100;
	/** Height of the decoded picture: 360, 480, 720 or 1080. Lower = less CPU and GPU. */
	public int quality = 480;
	/** Frames per second decoded. */
	public int fps = 30;
	/** Screens farther than this are not played (their sound would be silent anyway). */
	public int playDistance = 64;
	/** How near a screen must be before its media starts downloading, blocks. */
	public int preloadDistance = 32;
	/** 0..100: while a screen plays near you, how much darker the world and quieter the game get. 0 = off. */
	public int immersion = 0;
	/** Light around a playing screen that follows the sound: off, glow, or glow and a small bounce. */
	public AudioGlow audioGlow = AudioGlow.GLOW;
	/** The view narrows a little on the beat of a screen you hear. Off by default: it can make people dizzy. */
	public boolean beatZoom = false;
	/** Beat Saber latency correction, ms: positive if blocks arrive before you hear the beat. */
	public int beatSaberOffsetMs = 0;

	public enum AudioGlow {
		OFF, GLOW, PULSE, DANCE;

		public AudioGlow next() {
			return values()[(ordinal() + 1) % values().length];
		}
	}
	/** Volume of single screens, percent by screen id; a friend's loud screen can be turned down alone. */
	public java.util.Map<String, Integer> screenVolumes = new java.util.LinkedHashMap<>();
	/** Sound comes from the screen's place instead of from everywhere. */
	public boolean spatialAudio = true;
	public TimelineMode timeline = TimelineMode.LOOKING;
	/** The bar with time and viewers' heads lies under each screen in the world; off: above the hotbar. */
	public boolean timelineInWorld = true;
	/** Layout of this file; older ones are brought up to date on load. */
	public int version = 3;
	// files without "version" are from 1.0.0 and get migrated on load
	/** Detailed logs of downloads, FFmpeg and sync in latest.log, tagged [cinema-debug]. */
	public boolean debug = false;
	/**
	 * Language of the sound, when a video has several (YouTube dubs): "auto" follows the game's language,
	 * "original" always the video's own, or a code like "ru" or "en". Missing languages fall back to the original.
	 */
	public String audioLanguage = "auto";
	/**
	 * Percent the other screens get quieter by while you look at one; it stays the screen you watch until you look
	 * at another or walk out of its sound. Immersion makes them quieter still, by its own percent.
	 */
	public int focusQuieter = 60;
	/** Where FFmpeg comes from: "auto" (its own site, the server if that fails), "direct" or "server". */
	public String ffmpegSource = "auto";
	/** Use an FFmpeg already on this computer (on PATH) instead of downloading one. */
	public boolean useSystemFfmpeg = true;
	/** A particular FFmpeg to use, overrides the search; empty for none. */
	public String ffmpegPath = "";
	/** Draw a screen through the blocks it partly stands in. Off: blocks hide it like anything else. */
	public boolean seeThroughBlocks = false;
	/** Names over screens with nothing on them. */
	public boolean screenLabels = true;
	/** Let FFmpeg decode on the GPU where it can. */
	public boolean hardwareDecoding = false;
	/** Seconds that must be downloaded before you count as ready to start. */
	public int readySeconds = 10;
	/** Drift under this many milliseconds is left alone. */
	public int syncDeadZoneMs = 80;
	/** Drift over this many milliseconds is fixed by jumping, under it by playing a little faster or slower. */
	public int syncSeekMs = 3000;
	/** Most the speed changes to catch up, in percent. 0 = only jump. */
	public int syncMaxSpeedPercent = 5;
	/** Disk space for downloaded media in megabytes. */
	public int cacheMb = 2048;
	/** Minutes a played file stays on disk before it is deleted. */
	public int cacheKeepMinutes = 10;
	/** Empty the cache folder whenever the game starts. */
	public boolean clearCacheOnStart = true;
	/** Highest download speed in megabits per second. 0 = automatic: three times the video's own bitrate. */
	public int downloadLimitMbps = 0;
	/** Seconds downloaded ahead of playback. Less saves traffic when you leave early, more rides out hiccups. */
	public int bufferAheadSeconds = 90;
	/** Screens played at once, nearest first. Each costs a decoder and a texture. */
	public int maxActive = 4;
	/** Show screens other players put up. */
	public boolean othersScreens = true;
	/** Players whose screens are hidden for you: not drawn, not played, not downloaded. */
	public java.util.Set<String> hiddenOwners = new java.util.HashSet<>();

	public boolean hidden(java.util.UUID owner) {
		return owner != null && (!othersScreens && !owner.equals(selfId()) || hiddenOwners.contains(owner.toString()));
	}

	private static java.util.UUID selfId() {
		var player = net.minecraft.client.Minecraft.getInstance().player;
		return player == null ? null : player.getUUID();
	}

	public static ClientConfig get() {
		return current;
	}

	public DriftCorrector driftCorrector() {
		return new DriftCorrector(Math.max(10, syncDeadZoneMs) * 1_000_000L,
				Math.max(syncDeadZoneMs + 100, syncSeekMs) * 1_000_000L,
				Math.clamp(syncMaxSpeedPercent, 0, 15) / 100.0, 1_000_000_000L);
	}

	public int qualityHeight() {
		return switch (quality) {
			case 360, 480, 720, 1080 -> quality;
			default -> 480;
		};
	}

	private static ClientConfig load() {
		if (Files.isRegularFile(FILE)) {
			try {
				String json = Files.readString(FILE);
				ClientConfig config = GSON.fromJson(json, ClientConfig.class);
				if (config != null && !json.contains("\"version\"")) {
					config.version = 1;
				}
				if (config != null) {
					if (config.version < 2) {
						// 1.0.0 showed the bar whenever near; now only while looking at the screen
						config.timeline = TimelineMode.LOOKING;
						config.version = 2;
					}
					if (config.version < 3) {
						// 1.2.0 started loading at 24 blocks, a bit late for big screens
						config.preloadDistance = Math.max(config.preloadDistance, 32);
						config.version = 3;
					}
					config.clamp();
					return config;
				}
			} catch (IOException | RuntimeException e) {
				AbsoluteCinema.LOGGER.warn("Cannot read {}, using defaults", FILE, e);
			}
		}
		return new ClientConfig();
	}

	/** The language to hear ("ru"), or null for the video's own. */
	public String wantedAudioLanguage() {
		if (audioLanguage.equals("original")) {
			return null;
		}
		if (!audioLanguage.equals("auto")) {
			return audioLanguage;
		}
		String game = net.minecraft.client.Minecraft.getInstance().getLanguageManager().getSelected();
		String code = game == null ? "" : game.toLowerCase(java.util.Locale.ROOT).split("_")[0];
		return ru.deelter.absolutecinema.sync.MediaInfo.safeLanguage(code) ? code : null;
	}

	private void clamp() {
		volume = Math.clamp(volume, 0, 500);
		audioLanguage = audioLanguage == null ? "auto" : audioLanguage.strip().toLowerCase(java.util.Locale.ROOT)
				.replace('_', '-');
		if (!audioLanguage.equals("auto") && !audioLanguage.equals("original")
				&& !ru.deelter.absolutecinema.sync.MediaInfo.safeLanguage(audioLanguage)) {
			audioLanguage = "auto";
		}
		if (!java.util.List.of("auto", "direct", "server").contains(ffmpegSource)) {
			ffmpegSource = "auto";
		}
		fps = Math.clamp(fps, 10, 60);
		playDistance = Math.clamp(playDistance, 8, 256);
		preloadDistance = Math.clamp(preloadDistance, 8, 256);
		immersion = Math.clamp(immersion, 0, 100);
		focusQuieter = Math.clamp(focusQuieter, 0, 100);
		beatSaberOffsetMs = Math.clamp(beatSaberOffsetMs, -500, 500);
		if (audioGlow == null) {
			audioGlow = AudioGlow.GLOW;
		}
		screenVolumes = screenVolumes == null ? new java.util.LinkedHashMap<>()
				: new java.util.LinkedHashMap<>(screenVolumes);
		screenVolumes.replaceAll((id, percent) -> Math.clamp(percent, 0, 300));
		// personal screens get a new id each time: keep the file from growing without end
		if (screenVolumes.size() > 200) {
			var keep = new java.util.LinkedHashMap<String, Integer>();
			screenVolumes.entrySet().stream().skip(screenVolumes.size() - 200L)
					.forEach(entry -> keep.put(entry.getKey(), entry.getValue()));
			screenVolumes = keep;
		}
		readySeconds = Math.clamp(readySeconds, 1, 120);
		cacheMb = Math.clamp(cacheMb, 256, 65536);
		cacheKeepMinutes = Math.clamp(cacheKeepMinutes, 1, 10080);
		downloadLimitMbps = Math.clamp(downloadLimitMbps, 0, 1000);
		bufferAheadSeconds = Math.clamp(bufferAheadSeconds, 10, 3600);
		maxActive = Math.clamp(maxActive, 1, 16);
		if (hiddenOwners == null) {
			hiddenOwners = new java.util.HashSet<>();
		}
		if (timeline == null) {
			timeline = TimelineMode.LOOKING;
		}
	}

	public void save() {
		clamp();
		try {
			Files.createDirectories(FILE.getParent());
			Files.writeString(FILE, GSON.toJson(this));
		} catch (IOException e) {
			AbsoluteCinema.LOGGER.warn("Cannot save {}", FILE, e);
		}
	}
}
