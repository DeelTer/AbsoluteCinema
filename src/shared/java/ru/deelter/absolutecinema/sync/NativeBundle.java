package ru.deelter.absolutecinema.sync;

import java.util.List;
import java.util.Locale;

/**
 * Pinned FFmpeg archives, one per platform. The digest is compiled into both the mod and the plugin, so a
 * client accepts only exactly this file, whoever serves it. The plugin downloads them from {@code url} and
 * serves them from its relay as {@code natives/<archive>}; players never touch GitHub.
 *
 * @param member path of the ffmpeg executable inside the archive
 */
public record NativeBundle(String platform, String archive, String sha256, String member, String url) {

	private static final String BTBN = "https://github.com/BtbN/FFmpeg-Builds/releases/download/"
			+ "autobuild-2026-11-21-12-37/ffmpeg-n9.0.2-61-gd59078794d-";
	private static final String BTBN_MEMBER = "ffmpeg-n9.0.2-61-gd59078794d-";

	public static final List<NativeBundle> ALL = List.of(
			new NativeBundle("windows-x64", "windows-x64.zip",
					"af402c660610929e7bb795013372aef22da756f10b3c0c785aa62fabd328e237",
					BTBN_MEMBER + "win64-gpl-9.0/bin/ffmpeg.exe", BTBN + "win64-gpl-9.0.zip"),
			new NativeBundle("linux-x64", "linux-x64.tar.xz",
					"010499a8a9855e477b1a0ebfa9602832526ec80eb306b58213a2b6cda7149607",
					BTBN_MEMBER + "linux64-gpl-9.0/bin/ffmpeg", BTBN + "linux64-gpl-9.0.tar.xz"),
			new NativeBundle("linux-arm64", "linux-arm64.tar.xz",
					"beed6cce0226be087e78c691c15ec91e48f78ab2ca6aca0a017365ad9b19eb92",
					BTBN_MEMBER + "linuxarm64-gpl-9.0/bin/ffmpeg", BTBN + "linuxarm64-gpl-9.0.tar.xz"),
			// fully static: run on any Linux, also Alpine/musl where the glibc builds above can't start
			new NativeBundle("linux-x64-musl", "linux-x64-static.bin",
					"e7e7fb30477f717e6f55f9180a70386c62677ef8a4d4d1a5d948f4098aa3eb99", "ffmpeg",
					"https://github.com/eugeneware/ffmpeg-static/releases/download/b6.1.1/ffmpeg-linux-x64"),
			new NativeBundle("linux-arm64-musl", "linux-arm64-static.bin",
					"6bb182d0d75d23028db82e9e4f723ca69b853d055698486e6984ddb2c06fb8ce", "ffmpeg",
					"https://github.com/eugeneware/ffmpeg-static/releases/download/b6.1.1/ffmpeg-linux-arm64"),
			new NativeBundle("macos-x64", "macos-x64.zip",
					"4acc0be580f9b2788029eb7bd4d645ff87968911b0a62aeeb3940d42d54558d5",
					"ffmpeg", "https://evermeet.cx/ffmpeg/ffmpeg-9.0.2.zip"),
			new NativeBundle("macos-arm64", "macos-arm64.zip",
					"1f66e9a690a7f1c9e60b012379f8869c11818d1797f45b21dbb2f2564ba61ae1",
					"ffmpeg", "https://ffmpeg.martin-riedl.de/download/macos/arm64/1795207104_9.1/ffmpeg.zip"));

	/** @return the bundle for the machine this runs on, null if there is none */
	public static NativeBundle current() {
		String platform = currentPlatform();
		return platform == null ? null : forPlatform(platform);
	}

	public static NativeBundle forPlatform(String platform) {
		for (NativeBundle bundle : ALL) {
			if (bundle.platform.equals(platform)) {
				return bundle;
			}
		}
		return null;
	}

	public static NativeBundle forArchive(String archive) {
		for (NativeBundle bundle : ALL) {
			if (bundle.archive.equals(archive)) {
				return bundle;
			}
		}
		return null;
	}

	/** @return e.g. {@code linux-x64}, null for an unsupported OS or CPU */
	public static String currentPlatform() {
		String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
		String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
		boolean arm = arch.equals("aarch64") || arch.equals("arm64");
		if (!arm && !arch.equals("amd64") && !arch.equals("x86_64")) {
			return null;
		}
		String cpu = arm ? "arm64" : "x64";
		if (os.startsWith("windows")) {
			return arm ? null : "windows-x64";
		}
		if (os.startsWith("linux")) {
			return "linux-" + cpu + (musl() ? "-musl" : "");
		}
		if (os.startsWith("mac")) {
			return "macos-" + cpu;
		}
		return null;
	}

	/** Alpine and other musl systems: glibc builds don't start there. */
	public static boolean musl() {
		return java.nio.file.Files.exists(java.nio.file.Path.of("/lib/ld-musl-x86_64.so.1"))
				|| java.nio.file.Files.exists(java.nio.file.Path.of("/lib/ld-musl-aarch64.so.1"));
	}

	/** The static build for this CPU, a fallback when the usual Linux build does not start. */
	public static NativeBundle staticLinux() {
		String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
		return forPlatform(arch.equals("aarch64") || arch.equals("arm64") ? "linux-arm64-musl" : "linux-x64-musl");
	}

	/** A single executable, not an archive. */
	public boolean raw() {
		return archive.endsWith(".bin");
	}

	public boolean zip() {
		return archive.endsWith(".zip");
	}

	public String executableName() {
		return member.endsWith(".exe") ? "ffmpeg.exe" : "ffmpeg";
	}
}
