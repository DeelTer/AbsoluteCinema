package ru.deelter.absolutecinema.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;
import ru.deelter.absolutecinema.AbsoluteCinema;
import ru.deelter.absolutecinema.client.media.VideoDecoder;
import ru.deelter.absolutecinema.client.screen.ClientScreen;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.concurrent.CompletableFuture;

/** The textures of screens: one per playing video, one per cover picture. Main thread only. */
public final class ScreenTextures {

	private static final long MAX_COVER = 2L << 20;
	private static int counter;

	private ScreenTextures() {
	}

	/** Copies a decoded frame into the screen's texture, making the texture on first use. */
	/**
	 * The picture's colour for the glow: 24 points on a grid, black bars skipped, a little more saturated. A few
	 * reads per frame, eased over time so cuts don't flash.
	 */
	private static void sampleColor(ClientScreen screen, java.nio.ByteBuffer pixels, int width, int height) {
		if (width <= 0 || height <= 0 || pixels.capacity() < width * height * 4) {
			return;
		}
		detectFlash(screen, pixels, width, height);
		float r = 0, g = 0, b = 0;
		int count = 0;
		for (int gy = 1; gy <= 4; gy++) {
			for (int gx = 1; gx <= 6; gx++) {
				int x = width * gx / 7;
				int y = height * gy / 5;
				int at = (y * width + x) * 4;
				int pr = pixels.get(at) & 0xFF;
				int pg = pixels.get(at + 1) & 0xFF;
				int pb = pixels.get(at + 2) & 0xFF;
				if (pr + pg + pb < 30) {
					continue;
				}
				r += pr;
				g += pg;
				b += pb;
				count++;
			}
		}
		if (count == 0) {
			return;
		}
		r /= count;
		g /= count;
		b /= count;
		float mean = (r + g + b) / 3F;
		r = Math.clamp(mean + (r - mean) * 1.6F, 0F, 255F);
		g = Math.clamp(mean + (g - mean) * 1.6F, 0F, 255F);
		b = Math.clamp(mean + (b - mean) * 1.6F, 0F, 255F);
		sampleSides(screen, pixels, width, height);
		float[] c = screen.glowColor;
		c[0] += (r / 255F - c[0]) * 0.1F;
		c[1] += (g / 255F - c[1]) * 0.1F;
		c[2] += (b / 255F - c[2]) * 0.1F;
	}

	/**
	 * A flash: the whole picture turns nearly one colour and much brighter than the frame before, as in a cut
	 * through white. Same 24 points: their mean brightness against the last frame's, and how far apart they are.
	 */
	private static void detectFlash(ClientScreen screen, java.nio.ByteBuffer pixels, int width, int height) {
		float sum = 0, sumSq = 0, r = 0, g = 0, b = 0;
		int count = 0;
		for (int gy = 1; gy <= 4; gy++) {
			for (int gx = 1; gx <= 6; gx++) {
				int at = (height * gy / 5 * width + width * gx / 7) * 4;
				float pr = (pixels.get(at) & 0xFF) / 255F, pg = (pixels.get(at + 1) & 0xFF) / 255F;
				float pb = (pixels.get(at + 2) & 0xFF) / 255F;
				float luma = 0.3F * pr + 0.59F * pg + 0.11F * pb;
				sum += luma;
				sumSq += luma * luma;
				r += pr;
				g += pg;
				b += pb;
				count++;
			}
		}
		float mean = sum / count;
		float spread = (float) Math.sqrt(Math.max(0, sumSq / count - mean * mean));
		if (mean > 0.6F && spread < 0.08F && mean - screen.lastBrightness > 0.3F) {
			screen.flashAt = System.nanoTime();
			screen.flashColor[0] = r / count;
			screen.flashColor[1] = g / count;
			screen.flashColor[2] = b / count;
		}
		screen.lastBrightness = mean;
	}

	/** Colour of each side of the picture: a column of points near the left and right, a row near top and bottom. */
	private static void sampleSides(ClientScreen screen, java.nio.ByteBuffer pixels, int width, int height) {
		int[][] spots = new int[4][];
		for (int side = 0; side < 4; side++) {
			float r = 0, g = 0, b = 0;
			int count = 0;
			for (int i = 1; i <= 5; i++) {
				int x = side == 0 ? width / 6 : side == 1 ? width * 5 / 6 : width * i / 6;
				int y = side == 2 ? height / 6 : side == 3 ? height * 5 / 6 : height * i / 6;
				int at = (Math.min(y, height - 1) * width + Math.min(x, width - 1)) * 4;
				int pr = pixels.get(at) & 0xFF, pg = pixels.get(at + 1) & 0xFF, pb = pixels.get(at + 2) & 0xFF;
				if (pr + pg + pb < 30) {
					continue;
				}
				r += pr;
				g += pg;
				b += pb;
				count++;
			}
			if (count == 0) {
				continue;
			}
			float mean = (r + g + b) / 3F / count;
			float[] c = screen.sideColors[side];
			float[] target = {r / count, g / count, b / count};
			for (int k = 0; k < 3; k++) {
				float boosted = Math.clamp(mean + (target[k] - mean) * 1.8F, 0F, 255F) / 255F;
				c[k] += (boosted - c[k]) * 0.15F;
			}
		}
	}

	public static void upload(ClientScreen screen, VideoDecoder.Frame frame, int width, int height) {
		sampleColor(screen, frame.pixels(), width, height);
		Minecraft mc = Minecraft.getInstance();
		DynamicTexture texture = null;
		if (screen.videoTexture != null) {
			AbstractTexture existing = mc.getTextureManager().getTexture(screen.videoTexture);
			if (existing instanceof DynamicTexture dynamic && dynamic.getPixels() != null
					&& dynamic.getPixels().getWidth() == width && dynamic.getPixels().getHeight() == height) {
				texture = dynamic;
			} else {
				releaseVideo(screen);
			}
		}
		if (texture == null) {
			NativeImage image = new NativeImage(width, height, false);
			texture = new DynamicTexture(() -> "AbsoluteCinema screen", image);
			screen.videoTexture = Identifier.fromNamespaceAndPath(AbsoluteCinema.MOD_ID, "screen/" + (++counter));
			mc.getTextureManager().register(screen.videoTexture, texture);
		}
		NativeImage pixels = texture.getPixels();
		long bytes = (long) width * height * 4;
		if (frame.pixels().capacity() >= bytes) {
			MemoryUtil.memCopy(MemoryUtil.memAddress(frame.pixels()), pixels.getPointer(), bytes);
			texture.upload();
		}
	}

	public static void releaseVideo(ClientScreen screen) {
		if (screen.videoTexture != null) {
			Minecraft.getInstance().getTextureManager().release(screen.videoTexture);
			screen.videoTexture = null;
		}
	}

	/** Starts fetching the cover from the relay once; it appears when it has arrived. */
	public static void requestCover(ClientScreen screen, URI relay) {
		if (screen.media == null || screen.media.cover().isEmpty() || screen.coverTexture != null
				|| screen.coverRequested) {
			return;
		}
		if (!ru.deelter.absolutecinema.sync.MediaInfo.safePath(screen.media.cover())) {
			return;
		}
		int request = ++screen.coverRequest;
		screen.coverRequested = true;
		URI uri = relay.resolve(screen.media.cover());
		CompletableFuture.supplyAsync(() -> fetch(uri)).thenAcceptAsync(bytes -> {
			// the screen was removed, hidden or got other media meanwhile: a texture now would never be released
			if (bytes == null || screen.coverRequest != request || !screen.coverRequested
					|| screen.coverTexture != null) {
				return;
			}
			try {
				if (!smallPng(bytes)) {
					return;
				}
				NativeImage image = NativeImage.read(new ByteArrayInputStream(bytes));
				Identifier id = Identifier.fromNamespaceAndPath(AbsoluteCinema.MOD_ID, "cover/" + (++counter));
				Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "cover", image));
				screen.coverTexture = id;
			} catch (IOException | RuntimeException e) {
				AbsoluteCinema.LOGGER.debug("Bad cover picture", e);
			}
		}, Minecraft.getInstance());
	}

	public static void releaseCover(ClientScreen screen) {
		screen.coverRequest++;
		if (screen.coverTexture != null) {
			Minecraft.getInstance().getTextureManager().release(screen.coverTexture);
			screen.coverTexture = null;
		}
	}

	/**
	 * A PNG of at most 2048 pixels a side, read from its header before decoding: a small file can claim a huge
	 * picture (gigabytes once decoded), and a server is not trusted to send only what its own FFmpeg made.
	 */
	static boolean smallPng(byte[] bytes) {
		if (bytes.length < 24 || (bytes[0] & 0xFF) != 0x89 || bytes[1] != 'P' || bytes[2] != 'N' || bytes[3] != 'G'
				|| bytes[12] != 'I' || bytes[13] != 'H' || bytes[14] != 'D' || bytes[15] != 'R') {
			return false;
		}
		java.nio.ByteBuffer header = java.nio.ByteBuffer.wrap(bytes, 16, 8);
		int width = header.getInt();
		int height = header.getInt();
		return width > 0 && height > 0 && width <= 2048 && height <= 2048;
	}

	private static byte[] fetch(URI uri) {
		try {
			HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
			ru.deelter.absolutecinema.client.net.RelayAuth.apply(connection);
			connection.setInstanceFollowRedirects(false);
			connection.setConnectTimeout(8000);
			connection.setReadTimeout(15000);
			try (InputStream in = connection.getInputStream()) {
				if (connection.getResponseCode() != 200 || !"image/png".equals(connection.getContentType())) {
					return null;
				}
				byte[] bytes = in.readNBytes((int) MAX_COVER + 1);
				return bytes.length > MAX_COVER ? null : bytes;
			} finally {
				connection.disconnect();
			}
		} catch (IOException e) {
			return null;
		}
	}
}
