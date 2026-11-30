package ru.deelter.absolutecinema.plugin.command;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import ru.deelter.absolutecinema.plugin.CinemaPlugin;

/** Sends lang messages; an empty message in the lang file sends nothing. */
final class Feedback {

	private final CinemaPlugin plugin;

	Feedback(CinemaPlugin plugin) {
		this.plugin = plugin;
	}

	void send(CommandSender sender, String key, String... placeholders) {
		Component message = plugin.getLang().getMessage(key, sender, placeholders);
		if (message != null) {
			sender.sendMessage(message);
		}
	}

	void sendResolved(CommandSender sender, String key, TagResolver... resolvers) {
		Component message = plugin.getLang().getMessage(key, sender, resolvers);
		if (message != null) {
			sender.sendMessage(message);
		}
	}

	/** Shortens an import error to one line an admin can read in chat. */
	static String reason(Throwable error) {
		Throwable cause = error;
		while (cause.getCause() != null && cause.getMessage() == null) {
			cause = cause.getCause();
		}
		String text = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
		return text.length() > 200 ? text.substring(0, 200) + "…" : text;
	}
}
