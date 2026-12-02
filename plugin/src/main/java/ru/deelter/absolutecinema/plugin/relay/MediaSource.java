package ru.deelter.absolutecinema.plugin.relay;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What an admin or player typed, turned into one known kind of source with an address this plugin built itself.
 * Only these addresses ever reach yt-dlp, so a typed text can't become a yt-dlp option or reach a site that is
 * not on the list.
 *
 * @param key    file name stem in the media cache, {@code [a-z0-9-]}
 * @param target what yt-dlp or the downloader gets
 * @param live   known to be a live channel; other sources may also turn out live when loaded
 */
public record MediaSource(Kind kind, String key, String target, boolean audioOnly, boolean live) {

	public MediaSource(Kind kind, String key, String target, boolean audioOnly) {
		this(kind, key, target, audioOnly, false);
	}

	public enum Kind {
		YOUTUBE("YouTube"),
		YOUTUBE_SEARCH("YouTube"),
		SOUNDCLOUD("SoundCloud"),
		YANDEX_MUSIC("Yandex Music"),
		SPOTIFY("Spotify"),
		RUTUBE("RuTube"),
		VK("VK Video"),
		TWITCH("Twitch"),
		KICK("Kick"),
		/** A post on X (Twitter): its video, or its photos as a slideshow. */
		TWITTER("X"),
		TIKTOK("TikTok"),
		DIRECT("Link"),
		/** A file the admin put into the media folder. */
		LOCAL("File");

		private final String label;

		Kind(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}
	}

	private static final Pattern YOUTUBE_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
	private static final Pattern YANDEX_TRACK = Pattern.compile("(?:/album/(\\d{1,12}))?/track/(\\d{1,12})/?");
	private static final Pattern SPOTIFY_TRACK = Pattern.compile("(?:/intl-[a-z]{2}(?:-[a-zA-Z]{2})?)?/track/([A-Za-z0-9]{22})/?");
	private static final Pattern RUTUBE_VIDEO = Pattern.compile("/(?:video|shorts)/([0-9a-f]{32})/?");
	private static final Pattern VK_VIDEO = Pattern.compile("/(video|clip)(-?\\d{1,12}_\\d{1,12})/?");
	private static final Pattern SOUNDCLOUD_PATH = Pattern.compile("/[A-Za-z0-9_-]{1,100}/[A-Za-z0-9_-]{1,200}/?");
	private static final Pattern CHANNEL = Pattern.compile("/([A-Za-z0-9_]{1,30})/?");
	private static final Pattern TWITCH_VIDEO = Pattern.compile("/videos/(\\d{1,15})/?");
	private static final Pattern YOUTUBE_CHANNEL_LIVE =
			Pattern.compile("(/@[A-Za-z0-9._-]{1,100}|/channel/[A-Za-z0-9_-]{10,40}|/c/[A-Za-z0-9._-]{1,100})/live/?");
	private static final Pattern X_STATUS = Pattern.compile("/(?:[A-Za-z0-9_]{1,15}|i(?:/web)?)/status/(\\d{1,25})(?:/.*)?");
	private static final Pattern TIKTOK_VIDEO = Pattern.compile("/(@[A-Za-z0-9._-]{1,40})/video/(\\d{1,25})/?");
	private static final Pattern TIKTOK_SHORT = Pattern.compile("/(?:t/)?([A-Za-z0-9]{5,20})/?");
	private static final Pattern LOCAL_FILE = Pattern.compile("file:([a-z0-9-]{1,80}\\.(?:mp4|m4a|mp3|ogg|webm))");

	/**
	 * @param allowDirect whether links to any other site are taken as a media file
	 * @return null if the text is nothing this plugin plays
	 */
	public static MediaSource parse(String input, boolean allowDirect) {
		String value = input == null ? "" : input.strip();
		if (value.isEmpty() || value.length() > 2000) {
			return null;
		}
		Matcher local = LOCAL_FILE.matcher(value);
		if (local.matches()) {
			return new MediaSource(Kind.LOCAL, local.group(1).substring(0, local.group(1).lastIndexOf('.')),
					local.group(1), !local.group(1).endsWith(".mp4") && !local.group(1).endsWith(".webm"));
		}
		if (value.regionMatches(true, 0, "file:", 0, 5)) {
			return null;
		}
		if (YOUTUBE_ID.matcher(value).matches()) {
			return youtube(value);
		}
		URI uri;
		try {
			uri = URI.create(value);
		} catch (IllegalArgumentException e) {
			uri = null;
		}
		if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
			// plain words: search on YouTube
			if (value.contains("://") || value.length() > 200) {
				return null;
			}
			String query = value.replaceAll("[\\p{Cntrl}]", " ").strip();
			return new MediaSource(Kind.YOUTUBE_SEARCH, "ys-" + hash(query.toLowerCase(Locale.ROOT)),
					"ytsearch1:" + query, false);
		}
		String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
		if (!scheme.equals("https") && !scheme.equals("http")) {
			return null;
		}
		if (uri.getRawUserInfo() != null) {
			return null;
		}
		String host = uri.getHost().toLowerCase(Locale.ROOT);
		if (host.startsWith("www.")) {
			host = host.substring(4);
		}
		String path = uri.getRawPath() == null ? "" : uri.getRawPath();

		switch (host) {
			case "youtu.be" -> {
				return idFromPath(path.substring(Math.min(1, path.length())));
			}
			case "youtube.com", "m.youtube.com", "music.youtube.com" -> {
				// a channel's live page: whatever it streams now
				java.util.regex.Matcher channelLive = YOUTUBE_CHANNEL_LIVE.matcher(path);
				if (channelLive.matches()) {
					String clean = "https://www.youtube.com" + channelLive.group(1) + "/live";
					return new MediaSource(Kind.YOUTUBE, "yl-" + hash(clean.toLowerCase(Locale.ROOT)), clean, false, true);
				}
				for (String prefix : new String[]{"/shorts/", "/live/", "/embed/"}) {
					if (path.startsWith(prefix)) {
						return idFromPath(path.substring(prefix.length()));
					}
				}
				if (path.equals("/watch") && uri.getRawQuery() != null) {
					for (String param : uri.getRawQuery().split("&")) {
						if (param.startsWith("v=")) {
							return idFromPath(param.substring(2));
						}
					}
				}
				return null;
			}
			case "soundcloud.com", "m.soundcloud.com" -> {
				if (!SOUNDCLOUD_PATH.matcher(path).matches()) {
					return null;
				}
				String clean = "https://soundcloud.com" + stripSlash(path);
				return new MediaSource(Kind.SOUNDCLOUD, "sc-" + hash(clean), clean, true);
			}
			case "on.soundcloud.com" -> {
				if (!path.matches("/[A-Za-z0-9]{1,40}/?")) {
					return null;
				}
				String clean = "https://on.soundcloud.com" + stripSlash(path);
				return new MediaSource(Kind.SOUNDCLOUD, "sc-" + hash(clean), clean, true);
			}
			case "music.yandex.ru", "music.yandex.com", "music.yandex.by", "music.yandex.kz", "music.yandex.uz" -> {
				Matcher match = YANDEX_TRACK.matcher(path);
				if (!match.matches()) {
					return null;
				}
				String clean = match.group(1) == null
						? "https://music.yandex.ru/track/" + match.group(2)
						: "https://music.yandex.ru/album/" + match.group(1) + "/track/" + match.group(2);
				return new MediaSource(Kind.YANDEX_MUSIC, "ym-" + match.group(2), clean, true);
			}
			case "open.spotify.com" -> {
				Matcher match = SPOTIFY_TRACK.matcher(path);
				if (!match.matches()) {
					return null;
				}
				return new MediaSource(Kind.SPOTIFY, "sp-" + hash(match.group(1)),
						"https://open.spotify.com/track/" + match.group(1), true);
			}
			case "rutube.ru" -> {
				Matcher match = RUTUBE_VIDEO.matcher(path);
				if (!match.matches()) {
					return null;
				}
				return new MediaSource(Kind.RUTUBE, "rt-" + match.group(1).substring(0, 16),
						"https://rutube.ru/video/" + match.group(1) + "/", false);
			}
			case "vk.com", "m.vk.com", "vkvideo.ru", "m.vkvideo.ru", "vk.ru" -> {
				Matcher match = VK_VIDEO.matcher(path);
				if (!match.matches()) {
					return null;
				}
				return new MediaSource(Kind.VK, "vk-" + hash(match.group(2)),
						"https://vk.com/" + match.group(1) + match.group(2), false);
			}
			case "twitch.tv", "m.twitch.tv" -> {
				Matcher video = TWITCH_VIDEO.matcher(path);
				if (video.matches()) {
					return new MediaSource(Kind.TWITCH, "tw-" + video.group(1), "https://www.twitch.tv/videos/" + video.group(1),
							false);
				}
				Matcher channel = CHANNEL.matcher(path);
				if (!channel.matches()) {
					return null;
				}
				String name = channel.group(1).toLowerCase(Locale.ROOT);
				return new MediaSource(Kind.TWITCH, "tw-" + hash(name), "https://www.twitch.tv/" + name, false, true);
			}
			case "kick.com" -> {
				Matcher channel = CHANNEL.matcher(path);
				if (!channel.matches()) {
					return null;
				}
				String name = channel.group(1).toLowerCase(Locale.ROOT);
				return new MediaSource(Kind.KICK, "kk-" + hash(name), "https://kick.com/" + name, false, true);
			}
			case "x.com", "twitter.com", "mobile.twitter.com", "mobile.x.com", "fxtwitter.com", "vxtwitter.com",
					"fixupx.com", "fixvx.com" -> {
				Matcher match = X_STATUS.matcher(path);
				if (!match.matches()) {
					return null;
				}
				return new MediaSource(Kind.TWITTER, "x-" + hash(match.group(1)), "https://x.com/i/status/" + match.group(1),
						false);
			}
			case "tiktok.com", "m.tiktok.com" -> {
				Matcher match = TIKTOK_VIDEO.matcher(path);
				if (!match.matches()) {
					return null;
				}
				return new MediaSource(Kind.TIKTOK, "tt-" + hash(match.group(2)),
						"https://www.tiktok.com/" + match.group(1) + "/video/" + match.group(2), false);
			}
			case "vt.tiktok.com", "vm.tiktok.com" -> {
				// a short link: yt-dlp follows it to the video
				Matcher match = TIKTOK_SHORT.matcher(path);
				if (!match.matches()) {
					return null;
				}
				return new MediaSource(Kind.TIKTOK, "tt-" + hash(match.group(1)), "https://" + host + "/" + match.group(1) + "/",
						false);
			}
			default -> {
				if (!allowDirect) {
					return null;
				}
				String clean = uri.normalize().toString();
				return new MediaSource(Kind.DIRECT, "dl-" + hash(clean), clean, false);
			}
		}
	}

	private static MediaSource idFromPath(String part) {
		String id = stripSlash(part);
		int stop = id.indexOf('?');
		if (stop >= 0) {
			id = id.substring(0, stop);
		}
		return YOUTUBE_ID.matcher(id).matches() ? youtube(id) : null;
	}

	private static MediaSource youtube(String id) {
		return new MediaSource(Kind.YOUTUBE, "yt-" + hash(id), "https://www.youtube.com/watch?v=" + id, false);
	}

	private static String stripSlash(String value) {
		return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
	}

	/** Lower-case and short, because the cache key must be {@code [a-z0-9-]}, and YouTube IDs are case-sensitive. */
	static String hash(String value) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest, 0, 8);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
