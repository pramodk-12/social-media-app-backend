package com.pramod.gateway;

import com.sun.net.httpserver.HttpServer;
import org.springframework.test.context.DynamicPropertyRegistry;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/**
 * Stands in for every service behind the gateway: answers 200 to anything, with the identity headers
 * the gateway forwarded (userId, userName) as its body. The tests are about what the gateway does
 * before routing, so what is behind it doesn't matter, only that it answers and what it was told.
 */
final class StubBackend {

    private static final HttpServer SERVER = start();

    private StubBackend() {
    }

    /** Points every route of the gateway at the stub. */
    static void route(DynamicPropertyRegistry registry) {
        String url = "http://localhost:" + SERVER.getAddress().getPort();
        for (String service : new String[]{"AUTH", "USER", "POST", "FOLLOW", "NOTIFICATION", "FEED"}) {
            registry.add(service + "_SERVICE_URL", () -> url);
        }
    }

    private static String quoted(String value) {
        return value == null ? "null" : "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(Executors.newFixedThreadPool(16));
            server.createContext("/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                byte[] body = ("{\"userId\":" + quoted(exchange.getRequestHeaders().getFirst("X-User-Id"))
                        + ",\"userName\":" + quoted(exchange.getRequestHeaders().getFirst("X-User-Name")) + "}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
