package com.pramod.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.pramod.common.security.GatewayHeaders;
import com.pramod.feed.entities.FeedEntity;
import com.pramod.feed.entities.FeedPost;
import com.pramod.testsupport.TestcontainersConfiguration;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 9: a Redis that is down the worst way, accepting connections and never answering (a hung
 * process, or a network that drops packets). Feed reads still answer from MongoDB, and after the
 * first few the "redis" circuit breaker spares them the 500 ms Redis timeout.
 * <p>
 * Its own Spring context, without the Redis container: Redis is a socket that never replies.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestPropertySource(locations = "classpath:feed-test.properties")
class RedisDownFeedIT {

    private static final ServerSocket BLACKHOLE = blackhole();

    @DynamicPropertySource
    static void silentRedis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", () -> BLACKHOLE.getInetAddress().getHostAddress());
        registry.add("spring.data.redis.port", BLACKHOLE::getLocalPort);
    }

    @AfterAll
    static void closeBlackhole() throws IOException {
        BLACKHOLE.close();
    }

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @Test
    void withRedisHung_theFeedComesFromMongo_andSoonStopsWaitingOnRedis() {
        String reader = "reader" + UUID.randomUUID().toString().substring(0, 8);
        String postId = seedFeed(reader);
        CircuitBreaker breaker = circuitBreakers.circuitBreaker("redis");

        // The first read waits out the Redis timeout before falling back to MongoDB
        long start = System.nanoTime();
        assertThat(postIds(feed(reader))).containsExactly(postId);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThan(Duration.ofMillis(400));

        // A read makes several Redis calls; five failures open the breaker within a few reads
        int reads = 1;
        while (breaker.getState() != CircuitBreaker.State.OPEN && reads < 5) {
            assertThat(postIds(feed(reader))).containsExactly(postId);
            reads++;
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // From then on Redis is not asked: MongoDB alone, at MongoDB's speed
        for (int i = 0; i < 3; i++) {
            start = System.nanoTime();
            assertThat(postIds(feed(reader))).containsExactly(postId);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(300));
        }
    }

    private String seedFeed(String reader) {
        String postId = new ObjectId().toHexString();
        String author = "author" + UUID.randomUUID().toString().substring(0, 8);
        Instant at = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        mongo.insert(new FeedPost(postId, author, "post " + postId, at));
        FeedEntity row = new FeedEntity();
        row.setUserId(reader);
        row.setPostId(postId);
        row.setAuthorId(author);
        row.setCreatedAt(at);
        mongo.insert(row);
        return postId;
    }

    private JsonNode feed(String userId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(GatewayHeaders.USER_ID, userId);
        headers.set(GatewayHeaders.USER_NAME, userId);
        var response = http.exchange("/api/feed?limit=20", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertThat(response.getStatusCode().value()).as(String.valueOf(response.getBody())).isEqualTo(200);
        return response.getBody();
    }

    private static List<String> postIds(JsonNode page) {
        return page.get("items").findValuesAsText("postId");
    }

    /** Accepts connections and holds them open, never reading or writing a byte. */
    private static ServerSocket blackhole() {
        try {
            ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            List<Socket> held = new CopyOnWriteArrayList<>();
            Thread acceptor = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        held.add(server.accept());
                    } catch (IOException closed) {
                        return;
                    }
                }
            }, "redis-blackhole");
            acceptor.setDaemon(true);
            acceptor.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
