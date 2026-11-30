package ru.deelter.absolutecinema.plugin.relay;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Spotify's audio is DRM-protected, so only the name, artist and cover come from Spotify. The track itself is
 * then searched for where it can be played.
 */
final class SpotifyResolver {

	private static final Pattern OG_DESCRIPTION =
			Pattern.compile("<meta\\s+property=\"og:description\"\\s+content=\"([^\"]{1,400})\"");

	record Track(String title, String artist, String coverUrl) {
		String query() {
			return (artist.isBlank() ? title : artist + " - " + title).replaceAll("[\\p{Cntrl}]", " ").strip();
		}
	}

	private final HttpClient http = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NORMAL)
			.connectTimeout(Duration.ofSeconds(10))
			.build();

	Track resolve(String trackUrl) throws IOException {
		JsonObject embed = JsonParser.parseString(get("https://open.spotify.com/oembed?url="
				+ URLEncoder.encode(trackUrl, StandardCharsets.UTF_8))).getAsJsonObject();
		String title = embed.has("title") ? embed.get("title").getAsString() : "";
		String cover = embed.has("thumbnail_url") ? embed.get("thumbnail_url").getAsString() : "";
		if (title.isBlank()) {
			throw new IOException("Spotify did not name the track");
		}
		String artist = "";
		try {
			Matcher match = OG_DESCRIPTION.matcher(get(trackUrl));
			if (match.find()) {
				// "Artist · Song · 1987"
				artist = unescape(match.group(1).split(" · ")[0]).strip();
			}
		} catch (IOException ignored) {
			// the name alone is enough to search
		}
		return new Track(unescape(title), artist, cover);
	}

	static String searchTarget(Track track, String where) {
		return switch (where.toLowerCase()) {
			case "soundcloud" -> "scsearch1:" + track.query();
			default -> "ytsearch1:" + track.query() + " audio";
		};
	}

	private String get(String url) throws IOException {
		HttpRequest request = HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(15))
				.header("User-Agent", "Mozilla/5.0 (compatible; AbsoluteCinema/1.0)")
				.GET().build();
		try {
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() != 200) {
				throw new IOException("Spotify answered HTTP " + response.statusCode());
			}
			String body = response.body();
			return body.length() > (2 << 20) ? body.substring(0, 2 << 20) : body;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted", e);
		}
	}

	private static String unescape(String html) {
		return html.replace("&amp;", "&").replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'")
				.replace("&lt;", "<").replace("&gt;", ">");
	}
}
