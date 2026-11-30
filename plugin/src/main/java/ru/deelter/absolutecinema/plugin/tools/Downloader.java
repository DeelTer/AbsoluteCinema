package ru.deelter.absolutecinema.plugin.tools;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.function.LongConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Downloads of trusted files: a size cap, a deadline, a SHA-256 check before the file gets its final name, and a
 * list of mirrors tried one after another. Nothing half-downloaded is ever left under the final name.
 */
public final class Downloader {

	private static final Pattern SHA256 = Pattern.compile("(?i)\\b([0-9a-f]{64})\\b");
	private static final String USER_AGENT = "AbsoluteCinema/1.0";

	private final HttpClient http = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NORMAL)
			.connectTimeout(Duration.ofSeconds(15))
			.build();

	/**
	 * Tries each URL until one gives a file with the expected digest.
	 *
	 * @param sha256 expected digest, or null to accept anything (only for files checked another way)
	 */
	public void download(List<String> urls, Path target, String sha256, long maxBytes, LongConsumer progress)
			throws IOException {
		IOException last = new IOException("No download address");
		for (String url : urls) {
			try {
				downloadOnce(url, target, sha256, maxBytes, progress);
				return;
			} catch (IOException e) {
				last = new IOException(url + ": " + e.getMessage(), e);
			}
		}
		throw last;
	}

	private void downloadOnce(String url, Path target, String sha256, long maxBytes, LongConsumer progress)
			throws IOException {
		Files.createDirectories(target.toAbsolutePath().getParent());
		Path part = Files.createTempFile(target.toAbsolutePath().getParent(), target.getFileName().toString(), ".part");
		try {
			HttpRequest request = HttpRequest.newBuilder(URI.create(url))
					.timeout(Duration.ofMinutes(10))
					.header("User-Agent", USER_AGENT)
					.GET().build();
			HttpResponse<InputStream> response = send(request);
			if (response.statusCode() != 200) {
				response.body().close();
				throw new IOException("HTTP " + response.statusCode());
			}
			MessageDigest digest = sha256Digest();
			try (InputStream in = new DigestInputStream(response.body(), digest);
			     OutputStream out = Files.newOutputStream(part)) {
				byte[] buffer = new byte[1 << 16];
				long total = 0;
				for (int read; (read = in.read(buffer)) != -1; ) {
					total += read;
					if (total > maxBytes) {
						throw new IOException("File is larger than " + (maxBytes >> 20) + " MB");
					}
					out.write(buffer, 0, read);
					if (progress != null) {
						progress.accept(total);
					}
				}
			}
			String actual = HexFormat.of().formatHex(digest.digest());
			if (sha256 != null && !actual.equalsIgnoreCase(sha256)) {
				throw new IOException("Checksum mismatch, expected " + sha256 + ", got " + actual);
			}
			Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			Files.deleteIfExists(part);
		}
	}

	/** Downloads a small text file, e.g. a checksum list. */
	public String text(List<String> urls) throws IOException {
		IOException last = new IOException("No download address");
		for (String url : urls) {
			try {
				HttpRequest request = HttpRequest.newBuilder(URI.create(url))
						.timeout(Duration.ofSeconds(30))
						.header("User-Agent", USER_AGENT)
						.GET().build();
				HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
				if (response.statusCode() == 200 && response.body().length() < (1 << 20)) {
					return response.body();
				}
				last = new IOException(url + ": HTTP " + response.statusCode());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException("Interrupted", e);
			} catch (IOException | IllegalArgumentException e) {
				last = new IOException(url + ": " + e.getMessage(), e);
			}
		}
		throw last;
	}

	/** @return the digest listed for {@code fileName} in a {@code sha256sum}-style list, or the only one there */
	public static String digestFor(String checksums, String fileName) {
		for (String line : checksums.split("\\R")) {
			String trimmed = line.trim();
			if (trimmed.endsWith(fileName) || trimmed.endsWith("*" + fileName)) {
				Matcher match = SHA256.matcher(trimmed);
				if (match.find()) {
					return match.group(1).toLowerCase();
				}
			}
		}
		Matcher match = SHA256.matcher(checksums);
		if (match.find()) {
			String first = match.group(1);
			return match.find() ? null : first.toLowerCase();
		}
		return null;
	}

	public static String sha256(Path file) throws IOException {
		MessageDigest digest = sha256Digest();
		try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
			in.transferTo(OutputStream.nullOutputStream());
		}
		return HexFormat.of().formatHex(digest.digest());
	}

	private HttpResponse<InputStream> send(HttpRequest request) throws IOException {
		try {
			return http.send(request, HttpResponse.BodyHandlers.ofInputStream());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted", e);
		}
	}

	private static MessageDigest sha256Digest() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
