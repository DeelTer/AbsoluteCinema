package ru.deelter.absolutecinema.plugin.relay;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.slf4j.Logger;
import ru.deelter.absolutecinema.plugin.tools.Tool;
import ru.deelter.absolutecinema.plugin.tools.ToolManager;
import ru.deelter.absolutecinema.sync.ScreenStatus;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Turns a {@link MediaSource} into a file on the relay. Asking twice for the same source while it loads gives
 * the same future; a source loaded before comes straight from the cache.
 * <p>
 * What players get is always a file this server wrote: from sites yt-dlp knows it is remuxed, from any other
 * link it is decoded and encoded again, and every cover picture is drawn again as a small JPEG.
 */
public final class MediaImporter implements AutoCloseable {

	/** Hears how an import goes, from any thread. */
	@FunctionalInterface
	public interface Listener {
		void status(ScreenStatus status, float progress);
	}

	private final Logger logger;
	private final ToolManager tools;
	private final MediaLibrary library;
	private final Supplier<Set<String>> pinned;
	private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
	private final Map<String, CompletableFuture<MediaEntry>> loading = new ConcurrentHashMap<>();
	private final Map<String, Listener> listeners = new ConcurrentHashMap<>();
	private final SpotifyResolver spotify = new SpotifyResolver();
	private final SafeHttp safeHttp = new SafeHttp();
	private volatile ImportSettings settings;
	private volatile Semaphore slots;

	public MediaImporter(Logger logger, ToolManager tools, MediaLibrary library, Supplier<Set<String>> pinned,
	                     ImportSettings settings) {
		this.logger = logger;
		this.tools = tools;
		this.library = library;
		this.pinned = pinned;
		configure(settings);
	}

	public void configure(ImportSettings settings) {
		this.settings = settings;
		this.slots = new Semaphore(settings.parallelImports());
	}

	public ImportSettings settings() {
		return settings;
	}

	public MediaLibrary library() {
		return library;
	}

	/** @param listener told about progress; with a load already running, it replaces the earlier listener */
	/**
	 * The videos of a YouTube playlist, as links one by one, without downloading anything.
	 *
	 * @param max at most this many, from the start
	 */
	/** Titles of videos seen in playlists, by link: the queue shows them before anything is downloaded. */
	private final Map<String, String> playlistTitles = java.util.Collections.synchronizedMap(
			new java.util.LinkedHashMap<>(256, 0.75F, true) {
				@Override
				protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
					return size() > 5000;
				}
			});

	/** "zhest 1" from ".../zhest-1": what a list without titles (SoundCloud) still says about a track. */
	static String nameFromLink(String link) {
		String path = java.net.URI.create(link).getPath();
		if (path == null || path.isBlank()) {
			return "";
		}
		String last = path.replaceAll("/+$", "");
		last = last.substring(last.lastIndexOf('/') + 1);
		return java.net.URLDecoder.decode(last, java.nio.charset.StandardCharsets.UTF_8).replace('-', ' ')
				.replace('_', ' ').strip();
	}

	/** Where background music for pictures lies (ogg, mp3, m4a, wav); none, or no folder, means silence. */
	private volatile Path musicFolder;

	public void setMusicFolder(Path folder) {
		this.musicFolder = folder;
	}

	/** One of the tracks in the music folder, at random, or null. */
	private Path pictureMusic() {
		Path folder = musicFolder;
		if (folder == null || !Files.isDirectory(folder)) {
			return null;
		}
		try (var files = Files.list(folder)) {
			List<Path> tracks = files.filter(Files::isRegularFile)
					.filter(f -> f.getFileName().toString().toLowerCase(java.util.Locale.ROOT)
							.matches(".+\\.(ogg|mp3|m4a|wav|flac)"))
					.toList();
			return tracks.isEmpty() ? null
					: tracks.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(tracks.size()));
		} catch (IOException e) {
			return null;
		}
	}

	/** The title a playlist gave this link, or null. */
	public String playlistTitle(String link) {
		return playlistTitles.get(link);
	}

	/**
	 * Whether a link names a list rather than one video: a YouTube playlist or mix ({@code list=}, also on a watch
	 * link), a SoundCloud set or album, a Yandex Music album or playlist.
	 */
	public static boolean isPlaylist(String input) {
		try {
			java.net.URI uri = java.net.URI.create(input.strip());
			String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
			String path = uri.getPath() == null ? "" : uri.getPath();
			String query = uri.getRawQuery() == null ? "" : uri.getRawQuery();
			if (host.equals("youtube.com") || host.endsWith(".youtube.com")) {
				return (path.equals("/playlist") || path.equals("/watch"))
						&& java.util.Arrays.stream(query.split("&")).anyMatch(p -> p.startsWith("list=") && p.length() > 5);
			}
			if (host.equals("soundcloud.com") || host.equals("m.soundcloud.com")) {
				return path.matches("/[^/]+/sets/[^/]+/?");
			}
			if (host.startsWith("music.yandex.")) {
				return path.matches("/album/\\d+/?") || path.matches("/users/[^/]+/playlists/\\d+/?");
			}
			return false;
		} catch (IllegalArgumentException e) {
			return false;
		}
	}

	public CompletableFuture<List<String>> playlist(String url, int max) {
		return CompletableFuture.supplyAsync(() -> {
			try {
				List<String> command = new ArrayList<>(tools.requireCommand(Tool.YT_DLP));
				command.addAll(List.of("--ignore-config", "--no-plugin-dirs", "--no-cache-dir", "--no-colors",
						"--no-warnings", "--yes-playlist", "--playlist-end", Integer.toString(max),
						"--print", "%(webpage_url,url)s	%(title)s"));
				// the list only, no track is opened: fast, and a protected track can't fail the whole list
				command.add("--flat-playlist");
				if (!settings.proxy().isBlank()) {
					command.addAll(List.of("--proxy", settings.proxy()));
				}
				if (!settings.cookiesFile().isBlank() && Files.isRegularFile(Path.of(settings.cookiesFile()))) {
					command.addAll(List.of("--cookies", settings.cookiesFile()));
				}
				command.add("--");
				command.add(url);
				List<String> links = java.util.Collections.synchronizedList(new ArrayList<>());
				Processes.Result result = Processes.run(command, 120, line -> {
					String[] parts = line.strip().split("	", 2);
					// only links the server plays anyway: a known platform, one video, not live
					MediaSource source = MediaSource.parse(parts[0], false);
					if (source != null && !source.live()) {
						links.add(parts[0]);
						String title = parts.length > 1 && !parts[1].isBlank() && !parts[1].equals("NA")
								? parts[1].strip() : nameFromLink(parts[0]);
						if (!title.isBlank()) {
							playlistTitles.put(parts[0], title);
						}
					}
				});
				if (links.isEmpty()) {
					throw new IOException(result.tail().isBlank() ? "the playlist is empty or private" : result.tail());
				}
				return List.copyOf(links);
			} catch (IOException e) {
				throw new CompletionException(e);
			}
		}, executor);
	}

	public CompletableFuture<MediaEntry> load(MediaSource source, Listener listener) {
		MediaEntry cached = library.find(source.key());
		if (cached != null) {
			library.touch(source.key());
			if (cached.cover().endsWith(".jpg")) {
				// imported by an older version: the game only reads PNG
				return CompletableFuture.supplyAsync(() -> pngCover(cached), executor);
			}
			return CompletableFuture.completedFuture(cached);
		}
		if (listener != null) {
			listeners.put(source.key(), listener);
		}
		return loading.computeIfAbsent(source.key(), key -> CompletableFuture
				.supplyAsync(() -> {
					Semaphore gate = slots;
					try {
						gate.acquire();
						try {
							return importNow(source);
						} finally {
							gate.release();
						}
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						throw new CompletionException(new IOException("Interrupted"));
					} catch (IOException e) {
						throw new CompletionException(e);
					}
				}, executor)
				.whenComplete((entry, error) -> {
					loading.remove(key);
					listeners.remove(key);
				}));
	}

	private void report(MediaSource source, ScreenStatus status, float progress) {
		Listener listener = listeners.get(source.key());
		if (listener != null) {
			listener.status(status, progress);
		}
	}

	private MediaEntry importNow(MediaSource source) throws IOException {
		if (source.live()) {
			throw new YtDlp.LiveException();
		}
		Path ffmpegPath = tools.require(Tool.FFMPEG);
		Ffmpeg ffmpeg = new Ffmpeg(ffmpegPath);
		if (source.kind() == MediaSource.Kind.LOCAL) {
			return importLocal(source, ffmpeg);
		}
		ImportSettings settings = this.settings;
		library.makeRoom(settings.maxFileBytes(), pinned.get());
		Path work = Files.createTempDirectory(library.folder().getParent(), "import-");
		try {
			report(source, ScreenStatus.DOWNLOADING, 0);
			Path media;
			Path picture;
			String title;
			String artist;
			String language = "";
			Map<String, Path> tracks = new java.util.LinkedHashMap<>();
			boolean audioOnly = source.audioOnly();
			if (source.kind() == MediaSource.Kind.DIRECT) {
				Path raw = work.resolve("download.bin");
				safeHttp.download(URI.create(source.target()), raw, settings.maxFileBytes(), Duration.ofMinutes(30));
				report(source, ScreenStatus.CONVERTING, 0);
				Ffmpeg.Probe probe = ffmpeg.probe(raw);
				if (!probe.video() && !probe.audio()) {
					throw new IOException("the link is not a video or audio file");
				}
				audioOnly = !probe.video();
				// a picture: no sound and no length to speak of
				// a picture format, not just a short silent clip: an MP4 or GIF of a second is still a video
				boolean still = probe.image() && !probe.audio() && probe.durationNanos() < 1_000_000_000L;
				media = work.resolve(audioOnly ? "out.m4a" : "out.mp4");
				if (still) {
					ffmpeg.stillVideo(raw, media, settings.maxHeight(), settings.imageSeconds(), pictureMusic());
				} else if (audioOnly) {
					ffmpeg.transcodeAudio(raw, media, settings.maxDurationSeconds());
				} else {
					ffmpeg.transcodeVideo(raw, media, settings.maxHeight(), settings.maxDurationSeconds());
				}
				picture = probe.attachedPicture() || still ? raw : null;
				String path = URI.create(source.target()).getPath();
				title = path == null || path.isBlank() ? source.target() : path.substring(path.lastIndexOf('/') + 1);
				artist = URI.create(source.target()).getHost();
			} else {
				YtDlp ytDlp = new YtDlp(tools.requireCommand(Tool.YT_DLP), ffmpegPath,
						tools.status(Tool.DENO).ready() ? tools.status(Tool.DENO).path() : null);
				String target = source.target();
				SpotifyResolver.Track spotifyTrack = null;
				if (source.kind() == MediaSource.Kind.SPOTIFY) {
					spotifyTrack = spotify.resolve(source.target());
					target = SpotifyResolver.searchTarget(spotifyTrack, settings.spotifySearch());
				}
				YtDlp.Result result;
				try {
					result = ytDlp.download(target, work, audioOnly, settings,
							progress -> report(source, ScreenStatus.DOWNLOADING, (float) progress));
				} catch (IOException e) {
					if (source.kind() != MediaSource.Kind.TWITTER || e.getMessage() == null
							|| !e.getMessage().contains("No video could be found")) {
						throw e;
					}
					// a post with photos only: they become a slideshow
					result = tweetPhotos(source, work, ffmpeg, settings);
				}
				report(source, ScreenStatus.CONVERTING, 0);
				Ffmpeg.Probe probe = ffmpeg.probe(result.media());
				if (!probe.audio() && !probe.video()) {
					throw new IOException("the downloaded file has no audio or video");
				}
				audioOnly = audioOnly || !probe.video();
				media = work.resolve(audioOnly ? "out.m4a" : "out.mp4");
				ffmpeg.fastStart(result.media(), media);
				if (!audioOnly && result.infoFile() != null && (source.kind() == MediaSource.Kind.YOUTUBE
						|| source.kind() == MediaSource.Kind.YOUTUBE_SEARCH)) {
					language = YtDlp.originalLanguage(result.info());
					tracks = languages(ytDlp, ffmpeg, result, language, work, settings);
				}
				picture = result.thumbnail();
				JsonObject info = result.info();
				title = string(info, "track", string(info, "title", source.kind().label()));
				artist = string(info, "artist", artists(info, string(info, "creator",
						string(info, "uploader", string(info, "channel", "")))));
				if (spotifyTrack != null) {
					title = spotifyTrack.title();
					artist = spotifyTrack.artist().isBlank() ? artist : spotifyTrack.artist();
					if (!spotifyTrack.coverUrl().isBlank()) {
						try {
							Path spotifyCover = work.resolve("spotify-cover.bin");
							safeHttp.download(URI.create(spotifyTrack.coverUrl()), spotifyCover, 8L << 20,
									Duration.ofSeconds(30));
							picture = spotifyCover;
						} catch (IOException e) {
							logger.debug("No Spotify cover: {}", e.getMessage());
						}
					}
				}
			}
			long duration = ffmpeg.probe(media).durationNanos();
			if (duration > settings.maxDurationSeconds() * 1_000_000_000L) {
				throw new IOException("longer than sources.max-duration-minutes");
			}
			String extension = audioOnly ? ".m4a" : ".mp4";
			long size = Files.size(media);
			for (Path track : tracks.values()) {
				size += Files.size(track);
			}
			if (!library.makeRoom(size, pinned.get())) {
				throw new IOException("cache is full of media in use: raise relay.cache-limit-mb");
			}
			String cover = "";
			if (picture != null) {
				try {
					Path coverOut = work.resolve("cover-final.png");
					ffmpeg.cover(picture, coverOut);
					Files.move(coverOut, library.folder().resolve(source.key() + ".png"),
							StandardCopyOption.REPLACE_EXISTING);
					cover = "media/" + source.key() + ".png";
				} catch (IOException e) {
					logger.debug("No cover for {}: {}", source.key(), e.getMessage());
				}
			}
			String file = "media/" + source.key() + extension;
			List<String> languages = new ArrayList<>();
			for (Map.Entry<String, Path> track : tracks.entrySet()) {
				String trackFile = ru.deelter.absolutecinema.sync.MediaInfo.trackFile(file, track.getKey());
				if (ru.deelter.absolutecinema.sync.MediaInfo.safePath(trackFile)) {
					Files.move(track.getValue(), library.folder().getParent().resolve(trackFile),
							StandardCopyOption.REPLACE_EXISTING);
					languages.add(track.getKey());
				}
			}
			Files.move(media, library.folder().resolve(source.key() + extension), StandardCopyOption.REPLACE_EXISTING);
			MediaEntry entry = new MediaEntry(source.key(), file, cover, trim(title), trim(artist), duration, audioOnly,
					source.kind().label(), false, language, languages);
			library.save(entry);
			return entry;
		} finally {
			deleteTree(work);
		}
	}

	/**
	 * The video's sound in the languages {@code sources.audio-languages} lists, when YouTube has them (dubbed or
	 * auto-dubbed). Each is a separate small M4A; one that fails is left out, the video still plays.
	 *
	 * @return language to its file, ready to move into the cache
	 */
	private Map<String, Path> languages(YtDlp ytDlp, Ffmpeg ffmpeg, YtDlp.Result result, String original, Path work,
	                                    ImportSettings settings) {
		Map<String, Path> done = new java.util.LinkedHashMap<>();
		if (settings.audioLanguages().isEmpty()) {
			return done;
		}
		Map<String, String> picked = YtDlp.pickAudio(result.info(), settings.audioLanguages(), original);
		if (picked.isEmpty()) {
			return done;
		}
		try {
			Path folder = Files.createDirectory(work.resolve("languages"));
			Map<String, Path> files = ytDlp.formats(result.infoFile(), List.copyOf(picked.values()), folder, settings);
			for (Map.Entry<String, String> language : picked.entrySet()) {
				Path raw = files.get(language.getValue());
				if (raw == null) {
					continue;
				}
				try {
					Path out = folder.resolve("track-" + language.getKey() + ".m4a");
					ffmpeg.remuxAudio(raw, out);
					done.put(language.getKey(), out);
				} catch (IOException e) {
					logger.debug("No {} sound: {}", language.getKey(), e.getMessage());
				}
			}
			logger.info("Sound in {} besides the original ({})", done.keySet(), original.isEmpty() ? "?" : original);
		} catch (IOException e) {
			logger.warn("Other languages of the sound failed: {}", e.getMessage());
		}
		return done;
	}

	private static final int MAX_PHOTOS = 10;

	/**
	 * The photos of a post on X, which yt-dlp doesn't take, as a slideshow. The post is read through the public
	 * FxTwitter API (no account needed), and only pictures on X's own image host are fetched.
	 */
	private YtDlp.Result tweetPhotos(MediaSource source, Path work, Ffmpeg ffmpeg, ImportSettings settings)
			throws IOException {
		String id = source.target().substring(source.target().lastIndexOf('/') + 1);
		if (!id.matches("\\d{1,25}")) {
			throw new IOException("not a post on X");
		}
		Path page = work.resolve("post.json");
		safeHttp.download(URI.create("https://api.fxtwitter.com/status/" + id), page, 2L << 20, Duration.ofSeconds(30));
		JsonObject tweet;
		JsonArray photos;
		try {
			tweet = com.google.gson.JsonParser.parseString(Files.readString(page)).getAsJsonObject()
					.getAsJsonObject("tweet");
			JsonObject mediaJson = tweet == null ? null : tweet.getAsJsonObject("media");
			photos = mediaJson == null ? null : mediaJson.getAsJsonArray("photos");
		} catch (RuntimeException e) {
			throw new IOException("the post on X can't be read");
		}
		if (tweet == null || photos == null || photos.isEmpty()) {
			throw new IOException("the post on X has no video or photos");
		}
		List<Path> pictures = new ArrayList<>();
		for (JsonElement photo : photos) {
			if (pictures.size() >= MAX_PHOTOS) {
				break;
			}
			try {
				URI url = URI.create(photo.getAsJsonObject().get("url").getAsString());
				if (!"https".equals(url.getScheme()) || !"pbs.twimg.com".equals(url.getHost())
						|| url.getRawPath() == null || !url.getRawPath().matches("/media/[A-Za-z0-9_-]{1,40}\\.(jpg|png|webp)")) {
					continue;
				}
				// "large" is at most 2048 px: plenty for a screen, a fraction of "orig"
				Path picture = work.resolve("photo-" + pictures.size() + ".img");
				safeHttp.download(URI.create("https://pbs.twimg.com" + url.getRawPath() + "?name=large"), picture,
						16L << 20, Duration.ofSeconds(60));
				pictures.add(picture);
				report(source, ScreenStatus.DOWNLOADING, (float) pictures.size() / Math.min(photos.size(), MAX_PHOTOS));
			} catch (RuntimeException e) {
				logger.debug("Skipping a photo of {}: {}", source.key(), e.getMessage());
			}
		}
		if (pictures.isEmpty()) {
			throw new IOException("the post on X has no video or photos");
		}
		report(source, ScreenStatus.CONVERTING, 0);
		Path out = work.resolve("media.mp4");
		int each = Math.max(4, settings.imageSeconds() / pictures.size());
		if (pictures.size() == 1) {
			ffmpeg.stillVideo(pictures.getFirst(), out, settings.maxHeight(), settings.imageSeconds(), pictureMusic());
		} else {
			ffmpeg.slideshow(pictures, out, settings.maxHeight(), each, pictureMusic());
		}
		JsonObject info = new JsonObject();
		String text = string(tweet, "text", "")
				.replaceAll("https?://t\\.co/\\S+", "")
				.replaceAll("\\s+", " ").strip();
		info.addProperty("title", text.isBlank() ? source.kind().label() : text);
		if (tweet.get("author") instanceof JsonObject author) {
			info.addProperty("uploader", string(author, "name", string(author, "screen_name", "")));
		}
		return new YtDlp.Result(out, pictures.getFirst(), info, null);
	}

	private MediaEntry pngCover(MediaEntry entry) {
		try {
			Path jpg = library.folder().resolve(entry.key() + ".jpg");
			Path png = library.folder().resolve(entry.key() + ".png");
			new Ffmpeg(tools.require(Tool.FFMPEG)).cover(jpg, png);
			Files.deleteIfExists(jpg);
			MediaEntry upgraded = new MediaEntry(entry.key(), entry.file(), "media/" + entry.key() + ".png", entry.title(),
					entry.artist(), entry.durationNanos(), entry.audioOnly(), entry.source());
			library.save(upgraded);
			return upgraded;
		} catch (IOException e) {
			logger.debug("Cannot convert the cover of {}: {}", entry.key(), e.getMessage());
			return entry;
		}
	}

	/** A file the admin put in the media folder: only described, never changed. */
	private MediaEntry importLocal(MediaSource source, Ffmpeg ffmpeg) throws IOException {
		Path file = library.folder().resolve(source.target());
		if (!Files.isRegularFile(file)) {
			throw new IOException("no such file in the media folder");
		}
		Ffmpeg.Probe probe = ffmpeg.probe(file);
		String stem = source.key();
		MediaEntry entry = new MediaEntry(stem, "media/" + source.target(), "", stem, "", probe.durationNanos(),
				!probe.video(), MediaSource.Kind.LOCAL.label());
		library.save(entry);
		return entry;
	}

	private static String string(JsonObject json, String key, String fallback) {
		JsonElement value = json.get(key);
		return value != null && value.isJsonPrimitive() && !value.getAsString().isBlank() ? value.getAsString() : fallback;
	}

	private static String artists(JsonObject json, String fallback) {
		JsonElement value = json.get("artists");
		if (value instanceof JsonArray array && !array.isEmpty()) {
			StringBuilder names = new StringBuilder();
			for (JsonElement name : array) {
				if (!names.isEmpty()) {
					names.append(", ");
				}
				names.append(name.getAsString());
			}
			return names.toString();
		}
		return fallback;
	}

	private static String trim(String value) {
		String clean = value == null ? "" : value.replaceAll("[\\p{Cntrl}]", " ").strip();
		return clean.length() > 120 ? clean.substring(0, 120) : clean;
	}

	private static void deleteTree(Path root) {
		try (Stream<Path> files = Files.walk(root)) {
			for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
				Files.deleteIfExists(file);
			}
		} catch (IOException ignored) {
			// temp folder, cleaned on next start
		}
	}

	/** @return whether a failed load means the source is live, to be relayed instead of downloaded */
	public static boolean isLive(Throwable error) {
		Throwable cause = error;
		while (cause != null) {
			if (cause instanceof YtDlp.LiveException) {
				return true;
			}
			cause = cause.getCause();
		}
		return false;
	}

	/** Removes leftovers of imports that a crash or stop interrupted. */
	public static void cleanTemp(Path relayRoot) {
		try (Stream<Path> files = Files.list(relayRoot)) {
			for (Path dir : files.filter(f -> f.getFileName().toString().startsWith("import-")).toList()) {
				deleteTree(dir);
			}
		} catch (IOException ignored) {
			// nothing to clean
		}
	}

	@Override
	public void close() {
		executor.shutdownNow();
	}
}
