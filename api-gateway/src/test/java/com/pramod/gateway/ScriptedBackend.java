package com.pramod.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A backend that misbehaves on request, by path, and counts what reached it:
 * <ul>
 *   <li>{@code /auth/slow}: answers 200 after 2 s, slower than the old 1-second time limit;</li>
 *   <li>{@code /api/users/sleep}: answers after 5 s, past the route's 3-second timeout;</li>
 *   <li>{@code /api/follow/flaky}: always 503 ("overloaded, try again");</li>
 *   <li>{@code /api/notifications/broken}: always 500 (a bug);</li>
 *   <li>anything else: 200.</li>
 * </ul>
 */
final class ScriptedBackend {

    private static final Map<String, AtomicInteger> HITS = new ConcurrentHashMap<>();
    private static final HttpServer SERVER = start();

    private ScriptedBackend() {
    }

    static String url() {
        return "http://localhost:" + SERVER.getAddress().getPort();
    }

    /** A port nothing listens on: connecting to it is refused at once. */
    static String unreachableUrl() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return "http://localhost:" + socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** How many requests with this method and path reached the backend. */
    static int hits(String method, String path) {
        AtomicInteger count = HITS.get(method + " " + path);
        return count == null ? 0 : count.get();
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(Executors.newFixedThreadPool(32));
            server.createContext("/", ScriptedBackend::handle);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        HITS.computeIfAbsent(exchange.getRequestMethod() + " " + path, k -> new AtomicInteger()).incrementAndGet();
        exchange.getRequestBody().readAllBytes();

        int status = 200;
        if (path.startsWith("/auth/slow")) {
            sleep(2_000);
        } else if (path.startsWith("/api/users/sleep")) {
            sleep(5_000);
        } else if (path.startsWith("/api/follow/flaky")) {
            status = 503;
        } else if (path.startsWith("/api/notifications/broken")) {
            status = 500;
        }

        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        try {
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        } catch (IOException gatewayGaveUp) {
            // The gateway timed out and closed the connection first: expected for /api/users/sleep
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
