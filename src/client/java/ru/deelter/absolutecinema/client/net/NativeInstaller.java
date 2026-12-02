package ru.deelter.absolutecinema.client.net;

import ru.deelter.absolutecinema.sync.NativeBundle;
import ru.deelter.absolutecinema.sync.TarXz;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Gets FFmpeg for this machine from the server's relay. The archive must hash to the digest compiled into the
 * mod, whoever serves it; only then is the one executable taken out of it, by Java, no system {@code tar} needed.
 * The result lives in a folder named after the digest, so another build never mixes with this one.
 */
public final class NativeInstaller {

	private static final long LIMIT = 512L << 20;
	private static final long TIMEOUT = TimeUnit.MINUTES.toNanos(15);

	/** Bytes of the archive on disk and its full size while it downloads, -1 when unknown: for the screens. */
	private static volatile long fetched = -1;
	private static volatile long size = -1;

	private NativeInstaller() {
	}

	/** How much of the FFmpeg archive has arrived, 0..1, or -1 while nothing is known. */
	public static float progress() {
		long have = fetched;
		long total = size;
		return have < 0 || total <= 0 ? -1F : Math.clamp((float) have / total, 0F, 1F);
	}

	static synchronized Path install(URI relay, Path cache) throws IOException {
		NativeBundle bundle = NativeBundle.current();
		if (bundle == null) {
			throw new IOException("Unsupported FFmpeg platform " + System.getProperty("os.name") + " "
					+ System.getProperty("os.arch"));
		}
		Path dir = Files.createDirectories(cache.resolve(bundle.sha256()));
		Path binary = dir.resolve(bundle.executableName());
		Path archive = dir.resolve(bundle.archive());
		if (Files.isRegularFile(binary) && Files.isRegularFile(archive) && trusted(archive, bundle)) {
			return binary;
		}
		if (!Files.isRegularFile(archive) || !trusted(archive, bundle)) {
			fetchArchive(relay, dir, archive, bundle);
		}
		Path temp = Files.createTempFile(dir, "ffmpeg-", ".part");
		try {
			if (bundle.raw()) {
				Files.copy(archive, temp, StandardCopyOption.REPLACE_EXISTING);
			} else if (bundle.zip()) {
				try (ZipFile zip = new ZipFile(archive.toFile())) {
					String name = bundle.executableName();
					ZipEntry entry = zip.stream()
							.filter(e -> !e.isDirectory() && !e.getName().startsWith("__MACOSX/"))
							.filter(e -> e.getName().equals(name) || e.getName().endsWith("/" + name))
							.findFirst()
							.orElseThrow(() -> new IOException("Missing FFmpeg in archive"));
					try (InputStream in = zip.getInputStream(entry)) {
						copy(in, temp);
					}
				}
			} else {
				try (InputStream in = new BufferedInputStream(Files.newInputStream(archive));
				     OutputStream out = Files.newOutputStream(temp)) {
					if (!TarXz.extract(in, bundle.member(), out, LIMIT)) {
						throw new IOException("Missing FFmpeg in archive");
					}
				}
			}
			if (!bundle.executableName().endsWith(".exe") && !temp.toFile().setExecutable(true, true)) {
				throw new IOException("Cannot set executable permission");
			}
			Files.move(temp, binary, StandardCopyOption.REPLACE_EXISTING);
			return binary;
		} finally {
			Files.deleteIfExists(temp);
		}
	}

	/**
	 * Gets the archive from where the client config says: straight from the build's own site, the server's relay,
	 * or ("auto") the site first and the relay when the site is blocked or slow. The digest is pinned, so the source
	 * doesn't matter for safety, and a partial file carries over from one source to the other.
	 */
	private static void fetchArchive(URI relay, Path dir, Path archive, NativeBundle bundle) throws IOException {
		String mode = ru.deelter.absolutecinema.client.config.ClientConfig.get().ffmpegSource;
		URI direct = bundle.url() == null || bundle.url().isBlank() ? null : URI.create(bundle.url());
		URI server = relay.resolve("natives/" + bundle.archive());
		if (mode.equals("server") || direct == null) {
			download(server, dir, archive, bundle, 6, false);
		} else if (mode.equals("direct")) {
			download(direct, dir, archive, bundle, 6, true);
		} else {
			try {
				download(direct, dir, archive, bundle, 2, true);
			} catch (IOException e) {
				ru.deelter.absolutecinema.client.Debug.log("FFmpeg from {} failed ({}), trying the server",
						direct.getHost(), e.getMessage());
				download(server, dir, archive, bundle, 6, false);
			}
		}
	}

	/** Downloads the archive, resuming the partial file over a few tries: big file, unsteady lines. */
	private static void download(URI uri, Path dir, Path archive, NativeBundle bundle, int tries, boolean redirects)
			throws IOException {
		Path pending = dir.resolve(bundle.archive() + ".part");
		IOException last = null;
		for (int attempt = 1; attempt <= tries; attempt++) {
			long have = Files.isRegularFile(pending) ? Files.size(pending) : 0;
			HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
			// the relay wants the token; a build's own site ignores it
			if (!redirects) {
				RelayAuth.apply(connection);
			}
			// release pages redirect to their file storage; the relay never redirects
			connection.setInstanceFollowRedirects(redirects);
			connection.setUseCaches(false);
			connection.setConnectTimeout(8000);
			connection.setReadTimeout(redirects ? 10000 : 20000);
			if (have > 0) {
				connection.setRequestProperty("Range", "bytes=" + have + "-");
			}
			try {
				int code = connection.getResponseCode();
				if (code == 416) {
					Files.deleteIfExists(pending);
					continue;
				}
				if (code != 200 && code != 206) {
					throw new IOException("FFmpeg archive unavailable on the server (HTTP " + code + ")");
				}
				ru.deelter.absolutecinema.client.Debug.log("FFmpeg archive from {}: try {}, from byte {}", uri.getHost(),
						attempt, code == 206 ? have : 0);
				long from = code == 206 ? have : 0;
				long length = connection.getContentLengthLong();
				fetched = from;
				size = length > 0 ? from + length : -1;
				try (InputStream in = new java.io.FilterInputStream(connection.getInputStream()) {
					@Override
					public int read(byte[] b, int off, int len) throws IOException {
						int read = super.read(b, off, len);
						if (read > 0) {
							fetched += read;
						}
						return read;
					}
				}) {
					copy(in, pending, code == 206);
				}
				if (!trusted(pending, bundle)) {
					Files.deleteIfExists(pending);
					throw new IOException("Unexpected FFmpeg archive digest");
				}
				Files.move(pending, archive, StandardCopyOption.REPLACE_EXISTING);
				return;
			} catch (IOException e) {
				last = e;
				ru.deelter.absolutecinema.client.Debug.log("FFmpeg archive: try {} failed: {}", attempt, e.getMessage());
				if (e.getMessage() != null && e.getMessage().startsWith("FFmpeg archive unavailable")) {
					throw e;
				}
			} finally {
				connection.disconnect();
			}
			try {
				Thread.sleep(2000L * attempt);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException("interrupted");
			}
		}
		throw last != null ? last : new IOException("FFmpeg archive download failed");
	}

	private static boolean trusted(Path path, NativeBundle bundle) throws IOException {
		MessageDigest digest;
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
		try (InputStream in = new DigestInputStream(Files.newInputStream(path), digest)) {
			in.transferTo(OutputStream.nullOutputStream());
		}
		return HexFormat.of().formatHex(digest.digest()).equals(bundle.sha256());
	}

	private static void copy(InputStream in, Path dest) throws IOException {
		copy(in, dest, false);
	}

	private static void copy(InputStream in, Path dest, boolean append) throws IOException {
		try (OutputStream out = append ? Files.newOutputStream(dest, java.nio.file.StandardOpenOption.CREATE,
				java.nio.file.StandardOpenOption.APPEND) : Files.newOutputStream(dest)) {
			byte[] buffer = new byte[1 << 16];
			long total = 0;
			long started = System.nanoTime();
			for (int read; (read = in.read(buffer)) != -1; ) {
				if (System.nanoTime() - started > TIMEOUT) {
					throw new IOException("FFmpeg transfer timed out");
				}
				if ((total += read) > LIMIT) {
					throw new IOException("FFmpeg file exceeds size limit");
				}
				out.write(buffer, 0, read);
			}
		}
	}
}
