package com.pramod.feed;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Stands in for post-service's GET /api/posts/stats in every feed-service test (registered for all
 * test contexts in META-INF/spring.factories): 7 likes and 2 comments per post, liked by readers
 * whose id starts with "liker". A test can make it slow or failing, and count what reached it.
 */
public class StubPostService implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    public enum Mode {
        /** Answers at once. */
        OK,
        /** Answers after 400 ms: slower than the breaker's 300 ms "slow call", inside the 500 ms timeout. */
        SLOWISH,
        /** Answers after 2 s, past the 500 ms read timeout. */
        SLOW,
        /** 500: a bug in post-service. */
        ERROR,
        /** 503: post-service overloaded or restarting. */
        UNAVAILABLE
    }

    private static final AtomicReference<Mode> MODE = new AtomicReference<>(Mode.OK);
    private static final AtomicInteger HITS = new AtomicInteger();
    private static final AtomicReference<String> LAST_VIEWER = new AtomicReference<>();
    private static final HttpServer SERVER = start();

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        String url = "http://localhost:" + SERVER.getAddress().getPort();
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("stubPostService", Map.of("feed.post-stats.url", url)));
    }

    static void mode(Mode mode) {
        MODE.set(mode);
    }

    static int hits() {
        return HITS.get();
    }

    static String lastViewer() {
        return LAST_VIEWER.get();
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(Executors.newFixedThreadPool(64));
            server.createContext("/api/posts/stats", StubPostService::handle);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        HITS.incrementAndGet();
        String viewer = exchange.getRequestHeaders().getFirst("X-User-Id");
        LAST_VIEWER.set(viewer);

        Mode mode = MODE.get();
        sleep(switch (mode) {
            case SLOWISH -> 400;
            case SLOW -> 2_000;
            default -> 0;
        });
        int status = switch (mode) {
            case ERROR -> 500;
            case UNAVAILABLE -> 503;
            default -> 200;
        };

        String body = status == 200 ? stats(exchange.getRequestURI().getRawQuery(), viewer) : "{}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        try {
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        } catch (IOException callerGaveUp) {
            // feed-service timed out first: expected in SLOW mode
        }
    }

    private static String stats(String query, String viewer) {
        String ids = URLDecoder.decode(query.substring(query.indexOf("ids=") + 4), StandardCharsets.UTF_8);
        boolean liked = viewer != null && viewer.startsWith("liker");
        StringJoiner json = new StringJoiner(",", "[", "]");
        for (String id : ids.split(",")) {
            json.add("{\"postId\":\"" + id + "\",\"likeCount\":7,\"commentCount\":2,\"likedByMe\":" + liked + "}");
        }
        return json.toString();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
