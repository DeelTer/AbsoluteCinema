package ru.deelter.absolutecinema.test;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.*;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import ru.deelter.absolutecinema.client.AbsoluteCinemaClient;
import java.util.concurrent.TimeUnit;

public final class PaperGameTest implements FabricClientGameTest {
    public void runTest(ClientGameTestContext context) {
        String address=System.getProperty("cinema.test.paper");
        if (address==null) throw new IllegalStateException("Supply -PpaperAddress=localhost:PORT for the Paper integration test");
        context.runOnClient(mc -> ConnectScreen.startConnecting(new TitleScreen(),mc,ServerAddress.parseString(address),
            new ServerData("AbsoluteCinema test",address,ServerData.Type.OTHER),false,null));
        context.waitFor(mc -> mc.player!=null && AbsoluteCinemaClient.link().clock().isReady() && AbsoluteCinemaClient.link().relay()!=null,1200);
        try {
            ru.deelter.absolutecinema.client.net.NativeFailureCheck.run();
            var decoder=context.computeOnClient(mc -> AbsoluteCinemaClient.link().prepareDecoder()).get(120,TimeUnit.SECONDS);
            var process=new ProcessBuilder(decoder.toString(),"-version").redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                if (!process.waitFor(10,TimeUnit.SECONDS) || process.exitValue()!=0) throw new AssertionError("FFmpeg probe failed");
            } finally { process.destroyForcibly(); }
        } catch(Exception ex) { throw new AssertionError("Cannot prepare FFmpeg through Paper relay",ex); }
        finally {
            context.runOnClient(client -> client.disconnectFromWorld(net.minecraft.network.chat.Component.empty()));
            context.setScreen(TitleScreen::new);
        }
    }
}
