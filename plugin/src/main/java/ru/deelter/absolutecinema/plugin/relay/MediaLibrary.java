package ru.deelter.absolutecinema.plugin.relay;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The media folder of the relay: {@code <key>.mp4|.m4a}, {@code <key>.jpg} and {@code <key>.json} with what is
 * known about it. When it grows past the limit, what was played longest ago goes first, never what a screen
 * holds right now.
 */
public final class MediaLibrary {

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final String[] MEDIA_EXTENSIONS = {"mp4", "m4a", "mp3", "ogg", "webm"};

	private final Path folder;
	private volatile long limitBytes;

	public MediaLibrary(Path folder, long limitBytes) throws IOException {
		this.folder = Files.createDirectories(folder);
		this.limitBytes = limitBytes;
	}

	public Path folder() {
		return folder;
	}

	public void setLimit(long limitBytes) {
		this.limitBytes = limitBytes;
	}

	public synchronized MediaEntry find(String key) {
		Path json = folder.resolve(key + ".json");
		if (!Files.isRegularFile(json)) {
			return null;
		}
		try {
			MediaEntry entry = GSON.fromJson(Files.readString(json), MediaEntry.class);
			if (entry == null || !key.equals(entry.key()) || !Files.isRegularFile(folder.getParent().resolve(entry.file()))) {
				return null;
			}
			// a language whose file is gone (deleted by hand) is not offered
			List<String> tracks = entry.tracks().stream()
					.filter(t -> ru.deelter.absolutecinema.sync.MediaInfo.safeLanguage(t) && Files.isRegularFile(folder
							.getParent().resolve(ru.deelter.absolutecinema.sync.MediaInfo.trackFile(entry.file(), t))))
					.toList();
			return tracks.size() == entry.tracks().size() ? entry
					: new MediaEntry(entry.key(), entry.file(), entry.cover(), entry.title(), entry.artist(),
					entry.durationNanos(), entry.audioOnly(), entry.source(), entry.live(), entry.language(), tracks);
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	public synchronized void save(MediaEntry entry) throws IOException {
		Path json = folder.resolve(entry.key() + ".json");
		Path part = folder.resolve(entry.key() + ".json.part");
		Files.writeString(part, GSON.toJson(entry));
		Files.move(part, json, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}

	/** Marks the entry as just played, so it is the last to be removed. */
	public void touch(String key) {
		try {
			Files.setLastModifiedTime(folder.resolve(key + ".json"), FileTime.from(Instant.now()));
		} catch (IOException ignored) {
			// only an eviction hint
		}
	}

	/**
	 * Files the admin put into the folder by hand, without metadata yet. Names that can't be served (spaces,
	 * capitals, Cyrillic) are renamed once to a safe form, e.g. {@code Мой Фильм.MP4} to {@code moi-film.mp4}.
	 */
	public synchronized List<String> localFiles() {
		List<String> names = new ArrayList<>();
		try (Stream<Path> files = Files.list(folder)) {
			for (Path file : files.toList()) {
				String name = file.getFileName().toString();
				String safe = safeName(name);
				if (safe != null && !safe.equals(name) && !Files.exists(folder.resolve(safe))) {
					try {
						Files.move(file, folder.resolve(safe));
						name = safe;
					} catch (IOException ignored) {
						// still being uploaded, next time
					}
				}
				// "--": the sound of an import in another language, not a file of the admin's
				if (name.matches("[a-z0-9-]{1,80}\\.(mp4|m4a|mp3|ogg|webm)") && !name.contains("--")) {
					names.add(name);
				}
			}
		} catch (IOException ignored) {
			// empty list
		}
		names.sort(String::compareTo);
		return names;
	}


	private static final String[] CYRILLIC = {"а", "a", "б", "b", "в", "v", "г", "g", "д", "d", "е", "e", "ё", "e",
			"ж", "zh", "з", "z", "и", "i", "й", "i", "к", "k", "л", "l", "м", "m", "н", "n", "о", "o", "п", "p", "р", "r",
			"с", "s", "т", "t", "у", "u", "ф", "f", "х", "h", "ц", "ts", "ч", "ch", "ш", "sh", "щ", "sch", "ъ", "", "ы", "y",
			"ь", "", "э", "e", "ю", "yu", "я", "ya"};

	/** @return the name the relay can serve, null if it is no media file */
	static String safeName(String name) {
		int dot = name.lastIndexOf('.');
		if (dot <= 0) {
			return null;
		}
		String extension = name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
		if (!extension.matches("mp4|m4a|mp3|ogg|webm")) {
			return null;
		}
		String stem = name.substring(0, dot).toLowerCase(java.util.Locale.ROOT);
		for (int i = 0; i < CYRILLIC.length; i += 2) {
			stem = stem.replace(CYRILLIC[i], CYRILLIC[i + 1]);
		}
		stem = stem.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
		if (stem.isEmpty()) {
			stem = "file";
		}
		if (stem.length() > 80) {
			stem = stem.substring(0, 80).replaceAll("-+$", "");
		}
		return stem + "." + extension;
	}

	public synchronized long usedBytes() {
		try (Stream<Path> files = Files.list(folder)) {
			long total = 0;
			for (Path file : files.filter(Files::isRegularFile).toList()) {
				total += Files.size(file);
			}
			return total;
		} catch (IOException e) {
			return 0;
		}
	}

	/**
	 * Removes entries played longest ago until {@code needed} more bytes fit under the limit.
	 *
	 * @param pinned keys that must stay
	 * @return whether the space is there now
	 */
	public synchronized boolean makeRoom(long needed, Set<String> pinned) {
		long used = usedBytes();
		if (used + needed <= limitBytes) {
			return true;
		}
		List<Path> entries;
		try (Stream<Path> files = Files.list(folder)) {
			entries = files.filter(f -> f.getFileName().toString().endsWith(".json"))
					.sorted(Comparator.comparing(MediaLibrary::modified))
					.toList();
		} catch (IOException e) {
			return false;
		}
		for (Path json : entries) {
			String name = json.getFileName().toString();
			String key = name.substring(0, name.length() - ".json".length());
			MediaEntry entry = find(key);
			if (pinned.contains(key) || entry != null && MediaSource.Kind.LOCAL.label().equals(entry.source())) {
				// in use, or the admin's own file
				continue;
			}
			used -= remove(key);
			if (used + needed <= limitBytes) {
				return true;
			}
		}
		return used + needed <= limitBytes;
	}

	/**
	 * Removes imports not played for {@code days}. The admin's own files and media screens hold now stay.
	 *
	 * @return how many were removed
	 */
	public synchronized int removeOlderThan(int days, Set<String> pinned) {
		if (days <= 0) {
			return 0;
		}
		long cutoff = System.currentTimeMillis() - days * 86_400_000L;
		int removed = 0;
		List<Path> entries;
		try (Stream<Path> files = Files.list(folder)) {
			entries = files.filter(f -> f.getFileName().toString().endsWith(".json")).toList();
		} catch (IOException e) {
			return 0;
		}
		for (Path json : entries) {
			String name = json.getFileName().toString();
			String key = name.substring(0, name.length() - ".json".length());
			MediaEntry entry = find(key);
			if (pinned.contains(key) || entry != null && MediaSource.Kind.LOCAL.label().equals(entry.source())) {
				continue;
			}
			if (modified(json).toMillis() < cutoff) {
				remove(key);
				removed++;
			}
		}
		return removed;
	}

	/** @return bytes freed */
	public synchronized long remove(String key) {
		long freed = 0;
		List<String> names = new ArrayList<>(List.of(key + ".json", key + ".jpg", key + ".png"));
		for (String extension : MEDIA_EXTENSIONS) {
			names.add(key + "." + extension);
		}
		// its sound in other languages
		try (Stream<Path> files = Files.list(folder)) {
			files.map(f -> f.getFileName().toString())
					.filter(n -> n.startsWith(key + "--") && n.endsWith(".m4a"))
					.forEach(names::add);
		} catch (IOException ignored) {
			// nothing more to find
		}
		for (String name : names) {
			Path file = folder.resolve(name);
			try {
				if (Files.isRegularFile(file)) {
					freed += Files.size(file);
					Files.delete(file);
				}
			} catch (IOException ignored) {
				// in use on Windows, next time
			}
		}
		return freed;
	}

	private static FileTime modified(Path file) {
		try {
			return Files.getLastModifiedTime(file);
		} catch (IOException e) {
			return FileTime.fromMillis(0);
		}
	}
}
