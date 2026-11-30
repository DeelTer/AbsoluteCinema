package ru.deelter.absolutecinema.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import ru.deelter.absolutecinema.sync.Protocol;

/**
 * A message of {@link Protocol} on its plugin channel. Raw bytes, nothing around them: that is what a Paper
 * plugin receives and sends.
 */
public record CinemaPayload(byte[] data) implements CustomPacketPayload {

	public static final Type<CinemaPayload> TYPE = new Type<>(Identifier.parse(Protocol.CHANNEL));
	public static final StreamCodec<RegistryFriendlyByteBuf, CinemaPayload> CODEC = StreamCodec.of(
			(buffer, payload) -> buffer.writeBytes(payload.data),
			buffer -> {
				// a hard cap on what is read: anything bigger is dropped whole, never allocated
				if (buffer.readableBytes() > Protocol.MAX_SERVER_MESSAGE) {
					buffer.skipBytes(buffer.readableBytes());
					return new CinemaPayload(new byte[0]);
				}
				byte[] data = new byte[buffer.readableBytes()];
				buffer.readBytes(data);
				return new CinemaPayload(data);
			});

	@Override
	public Type<CinemaPayload> type() {
		return TYPE;
	}
}
