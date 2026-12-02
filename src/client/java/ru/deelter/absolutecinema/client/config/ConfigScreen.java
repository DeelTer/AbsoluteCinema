package ru.deelter.absolutecinema.client.config;

import me.shedaniel.clothconfig2.api.ConfigBuilder;
import me.shedaniel.clothconfig2.api.ConfigCategory;
import me.shedaniel.clothconfig2.api.ConfigEntryBuilder;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Settings screen, built with Cloth Config. Only loaded when Cloth Config is installed. */
final class ConfigScreen {

	private ConfigScreen() {
	}

	static Screen create(Screen parent) {
		ClientConfig config = ClientConfig.get();
		ClientConfig defaults = new ClientConfig();
		ConfigBuilder builder = ConfigBuilder.create().setParentScreen(parent)
				.setTitle(Component.translatable("absolutecinema.config.title"))
				.setSavingRunnable(config::save);
		ConfigEntryBuilder entry = builder.entryBuilder();

		ConfigCategory playback = builder.getOrCreateCategory(Component.translatable("absolutecinema.config.playback"));
		playback.addEntry(entry.startBooleanToggle(text("playback"), config.playback)
				.setDefaultValue(defaults.playback).setTooltip(tip("playback")).setSaveConsumer(v -> config.playback = v)
				.build());
		playback.addEntry(entry.startIntSlider(text("volume"), config.volume, 0, 500)
				.setDefaultValue(defaults.volume).setSaveConsumer(v -> config.volume = v).build());
		playback.addEntry(entry.startSelector(text("quality"), new Integer[]{360, 480, 720, 1080}, config.qualityHeight())
				.setDefaultValue(defaults.quality).setTooltip(tip("quality")).setSaveConsumer(v -> config.quality = v)
				.build());
		playback.addEntry(entry.startSelector(text("fps"), new Integer[]{24, 30, 60}, config.fps)
				.setDefaultValue(defaults.fps).setSaveConsumer(v -> config.fps = v).build());
		playback.addEntry(entry.startIntSlider(text("play_distance"), config.playDistance, 8, 256)
				.setDefaultValue(defaults.playDistance).setSaveConsumer(v -> config.playDistance = v).build());
		playback.addEntry(entry.startIntSlider(text("immersion"), config.immersion, 0, 100)
				.setDefaultValue(defaults.immersion).setTooltip(tip("immersion"))
				.setSaveConsumer(v -> config.immersion = v).build());
		playback.addEntry(entry.startIntSlider(text("focus_quieter"), config.focusQuieter, 0, 100)
				.setDefaultValue(defaults.focusQuieter).setTooltip(tip("focus_quieter"))
				.setSaveConsumer(v -> config.focusQuieter = v).build());
		playback.addEntry(entry.startIntSlider(text("preload_distance"), config.preloadDistance, 8, 256)
				.setDefaultValue(defaults.preloadDistance).setSaveConsumer(v -> config.preloadDistance = v).build());
		playback.addEntry(entry.startBooleanToggle(text("spatial_audio"), config.spatialAudio)
				.setDefaultValue(defaults.spatialAudio).setTooltip(tip("spatial_audio"))
				.setSaveConsumer(v -> config.spatialAudio = v).build());
		playback.addEntry(entry.startBooleanToggle(text("hardware_decoding"), config.hardwareDecoding)
				.setDefaultValue(defaults.hardwareDecoding).setTooltip(tip("hardware_decoding"))
				.setSaveConsumer(v -> config.hardwareDecoding = v).build());
		java.util.List<String> languages = new java.util.ArrayList<>(java.util.List.of("auto", "original", "ru", "en",
				"uk", "de", "fr", "es", "pt", "it", "pl", "tr", "ja", "ko", "zh", "ar", "hi", "id", "vi"));
		if (!languages.contains(config.audioLanguage)) {
			// a code typed into the file by hand stays selectable
			languages.add(config.audioLanguage);
		}
		playback.addEntry(entry.startSelector(text("audio_language"), languages.toArray(String[]::new),
						config.audioLanguage)
				.setDefaultValue(defaults.audioLanguage).setTooltip(tip("audio_language"))
				.setNameProvider(v -> v.equals("auto") || v.equals("original") ? text("audio_language." + v)
						: Component.literal(v.toUpperCase(java.util.Locale.ROOT)))
				.setSaveConsumer(v -> config.audioLanguage = v).build());
		playback.addEntry(entry.startEnumSelector(text("timeline"), ClientConfig.TimelineMode.class, config.timeline)
				.setDefaultValue(defaults.timeline)
				.setEnumNameProvider(v -> Component.translatable("absolutecinema.config.timeline."
						+ v.name().toLowerCase()))
				.setSaveConsumer(v -> config.timeline = v).build());
		playback.addEntry(entry.startBooleanToggle(text("timeline_in_world"), config.timelineInWorld)
				.setDefaultValue(defaults.timelineInWorld).setTooltip(tip("timeline_in_world"))
				.setSaveConsumer(v -> config.timelineInWorld = v).build());
		playback.addEntry(entry.startBooleanToggle(text("see_through"), config.seeThroughBlocks)
				.setDefaultValue(defaults.seeThroughBlocks).setTooltip(tip("see_through"))
				.setSaveConsumer(v -> config.seeThroughBlocks = v).build());
		playback.addEntry(entry.startBooleanToggle(text("screen_labels"), config.screenLabels)
				.setDefaultValue(defaults.screenLabels).setSaveConsumer(v -> config.screenLabels = v).build());

		ConfigCategory sync = builder.getOrCreateCategory(Component.translatable("absolutecinema.config.sync"));
		sync.addEntry(entry.startIntSlider(text("ready_seconds"), config.readySeconds, 1, 120)
				.setDefaultValue(defaults.readySeconds).setTooltip(tip("ready_seconds"))
				.setSaveConsumer(v -> config.readySeconds = v).build());
		sync.addEntry(entry.startIntSlider(text("dead_zone"), config.syncDeadZoneMs, 20, 1000)
				.setDefaultValue(defaults.syncDeadZoneMs).setTooltip(tip("dead_zone"))
				.setSaveConsumer(v -> config.syncDeadZoneMs = v).build());
		sync.addEntry(entry.startIntSlider(text("seek_threshold"), config.syncSeekMs, 500, 20000)
				.setDefaultValue(defaults.syncSeekMs).setTooltip(tip("seek_threshold"))
				.setSaveConsumer(v -> config.syncSeekMs = v).build());
		sync.addEntry(entry.startIntSlider(text("max_speed"), config.syncMaxSpeedPercent, 0, 15)
				.setDefaultValue(defaults.syncMaxSpeedPercent).setTooltip(tip("max_speed"))
				.setSaveConsumer(v -> config.syncMaxSpeedPercent = v).build());
		sync.addEntry(entry.startIntField(text("cache_mb"), config.cacheMb)
				.setDefaultValue(defaults.cacheMb).setMin(256).setMax(65536)
				.setSaveConsumer(v -> config.cacheMb = v).build());
		return builder.build();
	}

	private static Component text(String key) {
		return Component.translatable("absolutecinema.config." + key);
	}

	private static Component tip(String key) {
		return Component.translatable("absolutecinema.config." + key + ".tip");
	}
}
