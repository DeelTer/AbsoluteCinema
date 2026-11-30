package ru.deelter.absolutecinema.plugin.language;

import io.github.miniplaceholders.api.MiniPlaceholders;
import lombok.Getter;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import ru.deelter.absolutecinema.plugin.CinemaPlugin;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** MiniMessage lang files in {@code lang/}. An empty message is disabled: {@link #getMessage} returns null. */
@Getter
public final class Lang {

	private static final String[] BUNDLED = {"lang/en.yml", "lang/ru.yml"};

	private final CinemaPlugin plugin;
	private final Map<String, Map<String, String>> languageMessages = new HashMap<>();
	private final MiniMessage miniMessage = MiniMessage.miniMessage();
	private final boolean miniPlaceholders;
	private String defaultLanguage;
	private boolean autoDetect;

	public Lang(CinemaPlugin plugin) {
		this.plugin = plugin;
		this.miniPlaceholders = isMiniPlaceholdersAvailable();
		reload();
	}

	public void reload() {
		languageMessages.clear();
		defaultLanguage = plugin.getConfig().getString("language.default", "en");
		autoDetect = plugin.getConfig().getBoolean("language.auto-detect", true);

		for (String resource : BUNDLED) {
			if (!new File(plugin.getDataFolder(), resource).exists()) {
				plugin.saveResource(resource, false);
			}
		}
		File[] files = new File(plugin.getDataFolder(), "lang").listFiles((dir, name) -> name.endsWith(".yml"));
		if (files == null) {
			return;
		}
		for (File file : files) {
			YamlConfiguration cfg = YamlConfiguration.loadConfiguration(file);
			Map<String, String> messages = new HashMap<>();
            try (var bundled = plugin.getResource("lang/" + file.getName())) {
                if (bundled != null) {
                    var defaults = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(bundled, java.nio.charset.StandardCharsets.UTF_8)).getConfigurationSection("messages");
                    if (defaults != null) for (String key : defaults.getKeys(false)) messages.put(key, defaults.getString(key, ""));
                }
            } catch (java.io.IOException ex) { plugin.getSLF4JLogger().warn("Cannot read bundled translations",ex); }
			ConfigurationSection section = cfg.getConfigurationSection("messages");
			if (section != null) {
				for (String key : section.getKeys(false)) {
					messages.put(key, section.getString(key, ""));
				}
			}
			languageMessages.put(file.getName().replace(".yml", ""), messages);
		}
	}

	public @Nullable Component getMessage(String key, @Nullable CommandSender sender) {
		return getMessage(key, sender, TagResolver.empty());
	}

	public @Nullable Component getMessage(String key, @Nullable CommandSender sender, TagResolver... resolvers) {
		String raw = resolveRawMessage(key, sender instanceof Player p ? p : null);
		if (raw.isEmpty()) {
			return null;
		}
		return parseMessage(raw, sender, resolvers);
	}

	public @Nullable Component getMessage(String key, @Nullable CommandSender sender, String @NonNull ... placeholders) {
		if (placeholders.length % 2 != 0) {
			throw new IllegalArgumentException("Placeholders must be key-value pairs");
		}
		TagResolver[] resolvers = new TagResolver[placeholders.length / 2];
		for (int i = 0; i < placeholders.length; i += 2) {
			resolvers[i / 2] = Placeholder.unparsed(placeholders[i], placeholders[i + 1]);
		}
		return getMessage(key, sender, resolvers);
	}

	public Component parseMessage(String raw, @Nullable Audience viewer, TagResolver... resolvers) {
		TagResolver resolver = TagResolver.resolver(resolvers);
		if (miniPlaceholders) {
			resolver = TagResolver.resolver(resolver, MiniPlaceholders.audienceGlobalPlaceholders());
		}
		return miniMessage.deserialize(raw, viewer == null ? Audience.empty() : viewer, resolver);
	}

	public String getRaw(String key, @Nullable Player player) {
		return resolveRawMessage(key, player);
	}

	private String resolveRawMessage(String key, @Nullable Player player) {
		Map<String, String> messages = languageMessages.get(resolvePlayerLanguage(player));
		if (messages != null && messages.containsKey(key)) {
			return messages.get(key);
		}
		Map<String, String> fallback = languageMessages.get(defaultLanguage);
		if (fallback != null && fallback.containsKey(key)) {
			return fallback.get(key);
		}
		return key;
	}

	private String resolvePlayerLanguage(@Nullable Player player) {
		if (!autoDetect || player == null) {
			return defaultLanguage;
		}
		Locale locale = player.locale();
		String shortLang = locale.getLanguage().toLowerCase(Locale.ROOT);
		return languageMessages.containsKey(shortLang) ? shortLang : defaultLanguage;
	}

	private static boolean isMiniPlaceholdersAvailable() {
		try {
			Class.forName("io.github.miniplaceholders.api.MiniPlaceholders");
			return true;
		} catch (ClassNotFoundException _) {
			return false;
		}
	}
}
