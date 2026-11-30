package ru.deelter.absolutecinema.plugin.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import ru.deelter.absolutecinema.plugin.CinemaPlugin;

import java.util.List;
import java.util.Locale;

/** Arguments shared by the commands, with their suggestions. */
final class Arguments {

	static final String HERE = "here";

	private Arguments() {
	}

	static RequiredArgumentBuilder<CommandSourceStack, String> screen(CinemaPlugin plugin) {
		return screen(plugin, "screen");
	}

	static RequiredArgumentBuilder<CommandSourceStack, String> screen(CinemaPlugin plugin, String argument) {
		SuggestionProvider<CommandSourceStack> names = (context, builder) -> {
			String typed = builder.getRemainingLowerCase();
			if (HERE.startsWith(typed)) {
				builder.suggest(HERE);
			}
			for (String name : plugin.getScreens().names()) {
				if (name.startsWith(typed)) {
					builder.suggest(name);
				}
			}
			return builder.buildFuture();
		};
		return Commands.argument(argument, StringArgumentType.word()).suggests(names);
	}

	static RequiredArgumentBuilder<CommandSourceStack, String> source(CinemaPlugin plugin) {
		SuggestionProvider<CommandSourceStack> files = (context, builder) -> {
			String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
			for (String hint : List.of("https://youtu.be/", "https://soundcloud.com/", "https://music.yandex.ru/",
					"https://open.spotify.com/track/", "https://rutube.ru/video/", "https://vk.com/video")) {
				if (hint.startsWith(typed) && !typed.equals(hint)) {
					builder.suggest(hint);
				}
			}
			if (plugin.getImporter() != null) {
				for (String file : plugin.getImporter().library().localFiles()) {
					String value = "file:" + file;
					if (value.startsWith(typed)) {
						builder.suggest(value);
					}
				}
			}
			return builder.buildFuture();
		};
		return Commands.argument("source", StringArgumentType.greedyString()).suggests(files);
	}

	static RequiredArgumentBuilder<CommandSourceStack, String> time() {
		return Commands.argument("time", StringArgumentType.word()).suggests((context, builder) -> {
			for (String hint : List.of("0", "1:30", "10m", "+30", "-10")) {
				if (hint.startsWith(builder.getRemaining())) {
					builder.suggest(hint);
				}
			}
			return builder.buildFuture();
		});
	}
}
