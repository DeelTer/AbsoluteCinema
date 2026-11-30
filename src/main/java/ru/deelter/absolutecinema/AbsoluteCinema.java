package ru.deelter.absolutecinema;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.deelter.absolutecinema.net.CinemaPayload;

public final class AbsoluteCinema implements ModInitializer {

	public static final String MOD_ID = "absolutecinema";
	public static final Logger LOGGER = LoggerFactory.getLogger("AbsoluteCinema");

	@Override
	public void onInitialize() {
		PayloadTypeRegistry.serverboundPlay().register(CinemaPayload.TYPE, CinemaPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(CinemaPayload.TYPE, CinemaPayload.CODEC);
	}
}
