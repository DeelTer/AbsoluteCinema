package ru.deelter.absolutecinema.plugin.relay;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;

/**
 * Downloads from addresses players or admins typed. The server must not become a way to reach what only it can
 * reach: every address a host resolves to, and every redirect, is checked against private, loopback, link-local
 * and other special ranges before any request is made.
 */
final class SafeHttp {

	private static final int MAX_REDIRECTS = 5;

	private final HttpClient http = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER)
			.connectTimeout(Duration.ofSeconds(15))
			.build();

	void download(URI start, Path target, long maxBytes, Duration timeout) throws IOException {
		URI uri = start;
		for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
			checkPublic(uri);
			HttpRequest request = HttpRequest.newBuilder(uri)
					.timeout(timeout)
					.header("User-Agent", "AbsoluteCinema/1.0")
					.GET().build();
			HttpResponse<InputStream> response;
			try {
				response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException("Interrupted", e);
			}
			int status = response.statusCode();
			if (status >= 300 && status < 400) {
				response.body().close();
				String location = response.headers().firstValue("Location")
						.orElseThrow(() -> new IOException("Redirect without a location"));
				uri = uri.resolve(location);
				continue;
			}
			if (status != 200) {
				response.body().close();
				throw new IOException("HTTP " + status);
			}
			long declared = response.headers().firstValueAsLong("Content-Length").orElse(-1);
			if (declared > maxBytes) {
				response.body().close();
				throw new IOException("File is larger than the limit");
			}
			try (InputStream in = response.body(); OutputStream out = Files.newOutputStream(target)) {
				byte[] buffer = new byte[1 << 16];
				long total = 0;
				for (int read; (read = in.read(buffer)) != -1; ) {
					if ((total += read) > maxBytes) {
						throw new IOException("File is larger than the limit");
					}
					out.write(buffer, 0, read);
				}
			}
			return;
		}
		throw new IOException("Too many redirects");
	}

	static void checkPublic(URI uri) throws IOException {
		String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
		if (!scheme.equals("http") && !scheme.equals("https")) {
			throw new IOException("Only http and https links");
		}
		if (uri.getHost() == null || uri.getRawUserInfo() != null) {
			throw new IOException("Bad link");
		}
		int port = uri.getPort();
		if (port != -1 && port != 80 && port != 443 && port != 8080 && port != 8443) {
			throw new IOException("Port " + port + " is not allowed");
		}
		for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
			if (!isPublic(address)) {
				throw new IOException("Address " + address.getHostAddress() + " is not public");
			}
		}
	}

	static boolean isPublic(InetAddress address) {
		if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
				|| address.isSiteLocalAddress() || address.isMulticastAddress()) {
			return false;
		}
		byte[] raw = address.getAddress();
		if (address instanceof Inet6Address) {
			int first = raw[0] & 0xFF;
			// fc00::/7 unique local; ::ffff:0:0/96 mapped IPv4 is checked as IPv4 below
			if ((first & 0xFE) == 0xFC) {
				return false;
			}
			boolean mapped = true;
			for (int i = 0; i < 10; i++) {
				mapped &= raw[i] == 0;
			}
			if (mapped && (raw[10] & 0xFF) == 0xFF && (raw[11] & 0xFF) == 0xFF) {
				try {
					return isPublic(InetAddress.getByAddress(new byte[]{raw[12], raw[13], raw[14], raw[15]}));
				} catch (IOException e) {
					return false;
				}
			}
			return true;
		}
		int a = raw[0] & 0xFF;
		int b = raw[1] & 0xFF;
		return a != 0 && a != 10 && a != 127 && !(a == 100 && b >= 64 && b <= 127) && !(a == 169 && b == 254)
				&& !(a == 172 && b >= 16 && b <= 31) && !(a == 192 && b == 168) && !(a == 198 && (b == 18 || b == 19))
				&& a < 224;
	}
}
