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
	public static void upload(ClientScreen screen, VideoDecoder.Frame frame, int width, int height) {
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
		int generation = screen.generation;
		screen.coverRequested = true;
		URI uri = relay.resolve(screen.media.cover());
		CompletableFuture.supplyAsync(() -> fetch(uri)).thenAcceptAsync(bytes -> {
			if (bytes == null || screen.generation != generation || screen.coverTexture != null) {
				return;
			}
			try {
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
		if (screen.coverTexture != null) {
			Minecraft.getInstance().getTextureManager().release(screen.coverTexture);
			screen.coverTexture = null;
		}
	}

	private static byte[] fetch(URI uri) {
		try {
			HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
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
