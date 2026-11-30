package ru.deelter.absolutecinema.client.net;

import com.sun.net.httpserver.HttpServer;
import ru.deelter.absolutecinema.sync.NativeBundle;
import java.io.IOException;
import java.net.*;
import java.nio.file.*;

public final class NativeFailureCheck {
    public static void run() throws Exception {
        var nativeBundle=NativeBundle.current();
        if (nativeBundle==null) throw new AssertionError("Integration suite needs a supported platform");
        var cache=Files.createTempDirectory("cinema-invalid-");
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var url=URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/");
        server.start();
        try {
            expectFailure(url,cache,"unavailable");
            server.createContext("/natives/",e -> {
                try(e) { e.sendResponseHeaders(200,3); e.getResponseBody().write(new byte[]{1,2,3}); }
            });
            expectFailure(url,cache,"digest");
            try(var files=Files.list(cache.resolve(nativeBundle.sha256()))) {
                if(files.findAny().isPresent()) throw new AssertionError("Failed download left files in cache");
            }
        } finally {
            server.stop(0);
            Files.deleteIfExists(cache.resolve(nativeBundle.sha256()));
            Files.deleteIfExists(cache);
        }
    }

    private static void expectFailure(URI url,Path cache,String reason) throws Exception {
        try { NativeInstaller.install(url,cache); }
        catch(IOException expected) {
            if(expected.getMessage().contains(reason)) return;
            throw expected;
        }
        throw new AssertionError("Invalid native accepted: "+reason);
    }
}
