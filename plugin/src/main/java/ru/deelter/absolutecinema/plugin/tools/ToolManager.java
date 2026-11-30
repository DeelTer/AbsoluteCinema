package ru.deelter.absolutecinema.plugin.tools;

import org.bukkit.configuration.ConfigurationSection;
import org.slf4j.Logger;
import ru.deelter.absolutecinema.sync.NativeBundle;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Finds or installs FFmpeg, yt-dlp and Deno for the server, and the FFmpeg archives the relay gives to players.
 * <p>
 * Order for each tool: the path set in the config; then a copy this plugin downloads, tried in
 * {@code tools.directory}, in {@code plugins/AbsoluteCinema/tools} and in the system temp folder, because many
 * hosts mount the server folder {@code noexec}; then the system {@code PATH}. yt-dlp has one more way: its
 * pure-Python build run with {@code python3}, for systems where the bundled build can't start (musl, Alpine).
 * <p>
 * Downloads are checked against a SHA-256: pinned in the code for FFmpeg, taken from the release's own checksum
 * list for yt-dlp and Deno, which change too often to pin. yt-dlp is renewed after {@code tools.update-hours}.
 * <p>
 * Nothing here throws into the caller: a missing tool is a state with the exact reason it does not start, shown
 * by {@code /cinema tools}, in the log, and in the error a failed import gives.
 */
public final class ToolManager implements AutoCloseable {

	private static final long MAX_TOOL_BYTES = 512L << 20;

	private final Logger logger;
	private final Path dataDir;
	private final Path nativesDir;
	private final Downloader downloader = new Downloader();
	private final ExecutorService executor = Executors.newSingleThreadExecutor(
			Thread.ofPlatform().daemon().name("cinema-tools").factory());
	private final Map<Tool, Status> statuses = new EnumMap<>(Tool.class);
	private volatile Settings settings;
	private volatile CompletableFuture<Void> preparing = CompletableFuture.completedFuture(null);

	/**
	 * @param command how to run the tool, e.g. {@code [/path/ffmpeg]} or {@code [python3, /path/yt-dlp]}; null if
	 *                it can't be run
	 */
	public record Status(List<String> command, String version, String problem) {
		public boolean ready() {
			return command != null;
		}

		public Path path() {
			return command == null ? null : Path.of(command.getLast());
		}
	}

	public record Settings(boolean autoDownload, int updateHours, List<String> githubMirrors,
	                       Map<Tool, String> configured, List<String> clientPlatforms, String directory) {

		public static Settings from(ConfigurationSection tools, ConfigurationSection natives) {
			Map<Tool, String> configured = new EnumMap<>(Tool.class);
			for (Tool tool : Tool.values()) {
				configured.put(tool, tools == null ? "" : tools.getString(tool.command() + "-path", ""));
			}
			List<String> mirrors = tools == null ? List.of() : tools.getStringList("github-mirrors");
			if (mirrors.isEmpty()) {
				mirrors = List.of("https://github.com");
			}
			List<String> platforms = natives == null ? List.of() : natives.getStringList("platforms");
			return new Settings(tools == null || tools.getBoolean("auto-download", true),
					tools == null ? 24 : Math.max(1, tools.getInt("update-hours", 24)), mirrors, configured, platforms,
					tools == null ? "" : tools.getString("directory", ""));
		}
	}

	/** What happened when a tool was run once. */
	private record Probe(String version, String problem) {
		boolean ok() {
			return version != null;
		}
	}

	public ToolManager(Logger logger, Path dataDir, Path nativesDir) {
		this.logger = logger;
		this.dataDir = dataDir;
		this.nativesDir = nativesDir;
		for (Tool tool : Tool.values()) {
			statuses.put(tool, new Status(null, "", "not checked yet"));
		}
	}

	/** Checks and installs everything in the background. A call while one runs waits for that one. */
	public synchronized CompletableFuture<Void> prepare(Settings settings, boolean forceUpdate) {
		this.settings = settings;
		if (!preparing.isDone()) {
			return preparing;
		}
		preparing = CompletableFuture.runAsync(() -> {
			prepareFfmpeg(forceUpdate);
			prepareGithubTool(Tool.YT_DLP, forceUpdate);
			prepareGithubTool(Tool.DENO, forceUpdate);
			prepareClientNatives();
		}, executor);
		return preparing;
	}

	public CompletableFuture<Void> preparing() {
		return preparing;
	}

	public synchronized Status status(Tool tool) {
		return statuses.get(tool);
	}

	/** The executable of a native tool (FFmpeg, Deno). */
	public Path require(Tool tool) throws IOException {
		return Path.of(requireCommand(tool).getLast());
	}

	/** How to run a tool, which for yt-dlp may be {@code python3 <file>}. */
	public List<String> requireCommand(Tool tool) throws IOException {
		Status status = status(tool);
		if (!status.ready()) {
			throw new ToolMissingException(tool, status.problem());
		}
		return status.command();
	}

	private synchronized void set(Tool tool, Status status) {
		statuses.put(tool, status);
		if (status.ready()) {
			logger.info("{} ready: {} ({})", tool.command(), status.version(), String.join(" ", status.command()));
		} else {
			logger.warn("{} is unavailable: {}", tool.command(), status.problem());
		}
	}

	/** Folders to install into, in order: the configured one, the plugin's own, the system temp folder. */
	private List<Path> installDirs() {
		Set<Path> dirs = new LinkedHashSet<>();
		if (!settings.directory().isBlank()) {
			dirs.add(Path.of(settings.directory()).toAbsolutePath());
		}
		dirs.add(dataDir.resolve("tools").toAbsolutePath());
		dirs.add(Path.of(System.getProperty("java.io.tmpdir"), "absolutecinema-tools").toAbsolutePath());
		return List.copyOf(dirs);
	}

	// FFmpeg

	private void prepareFfmpeg(boolean forceUpdate) {
		Status configured = tryConfigured(Tool.FFMPEG);
		if (configured != null && configured.ready()) {
			set(Tool.FFMPEG, configured);
			return;
		}
		List<String> problems = new ArrayList<>();
		if (configured != null) {
			problems.add(configured.problem());
		}
		NativeBundle bundle = NativeBundle.current();
		if (bundle == null) {
			problems.add("no pinned FFmpeg build for " + System.getProperty("os.name") + " "
					+ System.getProperty("os.arch"));
		} else if (settings.autoDownload()) {
			// the usual build first, then on Linux the static one, which needs no system libraries at all
			List<NativeBundle> bundles = new ArrayList<>(List.of(bundle));
			NativeBundle fallback = NativeBundle.staticLinux();
			if (bundle.platform().startsWith("linux") && !bundle.equals(fallback)) {
				bundles.add(fallback);
			}
			for (NativeBundle candidate : bundles) try {
				Path archive = ensureArchive(candidate);
				for (Path dir : installDirs()) {
					Path binary = dir.resolve(candidate.raw() ? "ffmpeg-static" : candidate.executableName());
					try {
						Probe probe = Files.isRegularFile(binary) && !forceUpdate ? probe(Tool.FFMPEG, List.of(binary.toString()))
								: new Probe(null, "not installed");
						if (!probe.ok()) {
							Archives.extract(archive, candidate.member(), binary);
							probe = probe(Tool.FFMPEG, List.of(binary.toString()));
						}
						if (probe.ok()) {
							set(Tool.FFMPEG, new Status(List.of(binary.toString()), probe.version(), ""));
							return;
						}
						problems.add(dir + ": " + probe.problem());
					} catch (IOException e) {
						problems.add(dir + ": " + e.getMessage());
					}
				}
			} catch (IOException e) {
				problems.add(candidate.platform() + " download failed: " + e.getMessage());
			}
		}
		set(Tool.FFMPEG, fromPath(Tool.FFMPEG, problems));
	}

	/** Puts the pinned archive into the relay's natives folder, where players also get it. */
	private Path ensureArchive(NativeBundle bundle) throws IOException {
		Path archive = nativesDir.resolve(bundle.archive());
		if (Files.isRegularFile(archive) && Downloader.sha256(archive).equalsIgnoreCase(bundle.sha256())) {
			return archive;
		}
		logger.info("Downloading FFmpeg for {} ...", bundle.platform());
		downloader.download(mirrored(bundle.url()), archive, bundle.sha256(), MAX_TOOL_BYTES, null);
		logger.info("FFmpeg for {} downloaded", bundle.platform());
		return archive;
	}

	private void prepareClientNatives() {
		if (!settings.autoDownload()) {
			return;
		}
		for (String platform : settings.clientPlatforms()) {
			NativeBundle bundle = NativeBundle.forPlatform(platform.toLowerCase(Locale.ROOT));
			if (bundle == null) {
				logger.warn("Unknown platform in natives.platforms: {}", platform);
				continue;
			}
			try {
				ensureArchive(bundle);
			} catch (IOException e) {
				logger.warn("Cannot download FFmpeg for players on {}: {}. Put {} into {} by hand.", platform,
						e.getMessage(), bundle.archive(), nativesDir);
			}
		}
	}

	// yt-dlp and Deno, latest release with its own checksum list

	private void prepareGithubTool(Tool tool, boolean forceUpdate) {
		Status configured = tryConfigured(tool);
		if (configured != null && configured.ready()) {
			set(tool, configured);
			return;
		}
		List<String> problems = new ArrayList<>();
		if (configured != null) {
			problems.add(configured.problem());
		}
		Release release = release(tool, false);
		if (release == null) {
			problems.add("no build for " + System.getProperty("os.name") + " " + System.getProperty("os.arch"));
		} else if (settings.autoDownload()) {
			Status installed = installSomewhere(tool, release, forceUpdate, problems, List.of());
			if (installed != null) {
				set(tool, installed);
				return;
			}
		}
		if (tool == Tool.YT_DLP && settings.autoDownload()) {
			// the bundled build needs glibc and an executable temp folder; the Python one only needs python3
			for (String python : List.of("python3", "python")) {
				Probe hasPython = probe(Tool.YT_DLP, List.of(python, "--version"), false);
				if (!hasPython.ok()) {
					continue;
				}
				Status installed = installSomewhere(tool, release(tool, true), forceUpdate, problems, List.of(python));
				if (installed != null) {
					set(tool, installed);
					return;
				}
				break;
			}
		}
		set(tool, fromPath(tool, problems));
	}

	/** Downloads into the first folder where the tool then runs. */
	private Status installSomewhere(Tool tool, Release release, boolean forceUpdate, List<String> problems,
	                               List<String> runner) {
		for (Path dir : installDirs()) {
			Path binary = dir.resolve(release.executable());
			List<String> command = new ArrayList<>(runner);
			command.add(binary.toString());
			try {
				boolean stale = !Files.isRegularFile(binary) || Duration.between(
						Files.getLastModifiedTime(binary).toInstant(), Instant.now()).toHours() >= settings.updateHours();
				Probe probe = stale || forceUpdate ? new Probe(null, "not installed") : probe(tool, command);
				if (!probe.ok()) {
					try {
						install(tool, release, binary);
					} catch (IOException e) {
						// an old copy that works is better than none
						if (!Files.isRegularFile(binary)) {
							throw e;
						}
						logger.warn("Cannot update {}: {}", tool.command(), e.getMessage());
					}
					probe = probe(tool, command);
				}
				if (probe.ok()) {
					return new Status(List.copyOf(command), probe.version(), "");
				}
				problems.add(String.join(" ", command) + ": " + probe.problem());
			} catch (IOException e) {
				problems.add(dir + ": " + e.getMessage());
			}
		}
		return null;
	}

	private void install(Tool tool, Release release, Path binary) throws IOException {
		logger.info("Downloading {} ({}) ...", tool.command(), release.asset());
		Files.createDirectories(binary.getParent());
		String sums = downloader.text(mirrored(release.base() + release.checksums()));
		String digest = Downloader.digestFor(sums, release.asset());
		if (digest == null) {
			throw new IOException("no checksum for " + release.asset());
		}
		if (release.asset().endsWith(".zip")) {
			Path archive = binary.resolveSibling(release.asset());
			try {
				downloader.download(mirrored(release.base() + release.asset()), archive, digest, MAX_TOOL_BYTES, null);
				Archives.extract(archive, release.executable(), binary);
			} finally {
				Files.deleteIfExists(archive);
			}
		} else {
			downloader.download(mirrored(release.base() + release.asset()), binary, digest, MAX_TOOL_BYTES, null);
			Archives.makeExecutable(binary);
		}
		Files.setLastModifiedTime(binary, FileTime.from(Instant.now()));
	}

	private record Release(String base, String asset, String checksums, String executable) {
	}

	/** @param python the platform-independent zipapp of yt-dlp, run by python3 */
	private static Release release(Tool tool, boolean python) {
		String platform = NativeBundle.currentPlatform();
		if (platform == null && !python) {
			return null;
		}
		return switch (tool) {
			case YT_DLP -> {
				String base = "/yt-dlp/yt-dlp/releases/latest/download/";
				if (python) {
					yield new Release(base, "yt-dlp", "SHA2-256SUMS", "yt-dlp.pyz");
				}
				String asset = switch (platform) {
					case "windows-x64" -> "yt-dlp.exe";
					case "linux-x64" -> "yt-dlp_linux";
					case "linux-arm64" -> "yt-dlp_linux_aarch64";
					case "linux-x64-musl" -> "yt-dlp_musllinux";
					case "linux-arm64-musl" -> "yt-dlp_musllinux_aarch64";
					default -> "yt-dlp_macos";
				};
				yield new Release(base, asset, "SHA2-256SUMS", platform.startsWith("windows") ? "yt-dlp.exe" : "yt-dlp");
			}
			case DENO -> {
				if (platform.endsWith("-musl")) {
					// Deno has no musl build; Bun does, and yt-dlp runs it just as well
					String asset = platform.startsWith("linux-arm64") ? "bun-linux-aarch64-musl.zip"
							: "bun-linux-x64-musl-baseline.zip";
					yield new Release("/oven-sh/bun/releases/latest/download/", asset, "SHASUMS256.txt", "bun");
				}
				String triple = switch (platform) {
					case "windows-x64" -> "x86_64-pc-windows-msvc";
					case "linux-x64" -> "x86_64-unknown-linux-gnu";
					case "linux-arm64" -> "aarch64-unknown-linux-gnu";
					case "macos-x64" -> "x86_64-apple-darwin";
					default -> "aarch64-apple-darwin";
				};
				String asset = "deno-" + triple + ".zip";
				yield new Release("/denoland/deno/releases/latest/download/", asset, asset + ".sha256sum",
						platform.startsWith("windows") ? "deno.exe" : "deno");
			}
			case FFMPEG -> null;
		};
	}

	/** Rewrites a github.com address for each configured mirror, keeping other hosts as they are. */
	private List<String> mirrored(String pathOrUrl) {
		List<String> urls = new ArrayList<>();
		String path = pathOrUrl.startsWith("/") ? pathOrUrl
				: pathOrUrl.startsWith("https://github.com/") ? pathOrUrl.substring("https://github.com".length()) : null;
		if (path == null) {
			urls.add(pathOrUrl);
			return urls;
		}
		for (String mirror : settings.githubMirrors()) {
			urls.add((mirror.endsWith("/") ? mirror.substring(0, mirror.length() - 1) : mirror) + path);
		}
		return urls;
	}

	// checks

	/** @return null if nothing is configured */
	private Status tryConfigured(Tool tool) {
		String configured = settings.configured().getOrDefault(tool, "");
		if (configured.isBlank()) {
			return null;
		}
		List<String> command = List.of(configured.strip().split("\\s+"));
		Probe probe = probe(tool, command);
		return probe.ok() ? new Status(command, probe.version(), "")
				: new Status(null, "", "configured " + configured + ": " + probe.problem());
	}

	private Status fromPath(Tool tool, List<String> problems) {
		Probe probe = probe(tool, List.of(tool.command()));
		if (probe.ok()) {
			return new Status(List.of(tool.command()), probe.version(), "");
		}
		problems.add("not on PATH");
		return new Status(null, "", String.join("; ", problems));
	}

	private static Probe probe(Tool tool, List<String> command) {
		return probe(tool, command, true);
	}

	/** Runs the tool once to see if it works, and if not, says why in words an admin can act on. */
	private static Probe probe(Tool tool, List<String> command, boolean addFlag) {
		List<String> full = new ArrayList<>(command);
		if (addFlag) {
			full.add(tool.versionFlag());
		}
		Process process = null;
		try {
			process = new ProcessBuilder(full).redirectErrorStream(true).start();
			byte[] output = process.getInputStream().readNBytes(1 << 16);
			if (!process.waitFor(30, TimeUnit.SECONDS)) {
				return new Probe(null, "did not answer within 30 s");
			}
			String text = new String(output, StandardCharsets.UTF_8).strip();
			String first = text.isEmpty() ? "" : text.lines().findFirst().orElse("").strip();
			if (process.exitValue() != 0) {
				return new Probe(null, "exit code " + process.exitValue() + (first.isEmpty() ? "" : ": " + first)
						+ hintFor(text));
			}
			return new Probe(first.isEmpty() ? "?" : first, "");
		} catch (IOException e) {
			return new Probe(null, explain(e.getMessage(), command.getFirst()));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return new Probe(null, "interrupted");
		} finally {
			if (process != null) {
				process.destroyForcibly();
			}
		}
	}

	private static String explain(String message, String executable) {
		String text = message == null ? "" : message;
		if (text.contains("error=13") || text.contains("Permission denied")) {
			return "not allowed to run files there (the disk is mounted noexec?): set tools.directory to a folder "
					+ "where programs may run";
		}
		if (text.contains("error=2") || text.contains("No such file")) {
			return Files.isRegularFile(Path.of(executable))
					? "the file is there but the system can't start it: missing glibc (Alpine/musl?) or another CPU"
					: "not found";
		}
		if (text.contains("error=8") || text.contains("Exec format error")) {
			return "built for another CPU or OS";
		}
		return text;
	}

	private static String hintFor(String output) {
		String text = output.toLowerCase(Locale.ROOT);
		if (text.contains("glibc") || text.contains("libc.so") || text.contains("ld-linux")) {
			return " (needs glibc: Alpine/musl systems can't run this build)";
		}
		if (text.contains("failed to execute script") || text.contains("cannot open self")
				|| text.contains("error loading python")) {
			return " (the temp folder may be mounted noexec)";
		}
		return "";
	}

	@Override
	public void close() {
		executor.shutdownNow();
	}

	/** A tool is needed and is not there. The message says why, for the admin. */
	public static final class ToolMissingException extends IOException {
		private final Tool tool;

		public ToolMissingException(Tool tool, String reason) {
			super(tool.command() + " is unavailable: " + reason);
			this.tool = tool;
		}

		public Tool tool() {
			return tool;
		}
	}
}
