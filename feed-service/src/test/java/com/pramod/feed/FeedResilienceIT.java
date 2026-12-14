package com.pramod.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.security.GatewayHeaders;
import com.pramod.feed.entities.FeedEntity;
import com.pramod.feed.entities.FollowEdge;
import com.pramod.testsupport.RedisTestcontainersConfiguration;
import com.pramod.testsupport.TestcontainersConfiguration;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Phase 9: a feed page's counts come from post-service (StubPostService), and post-service being
 * slow, failing or overloaded costs the feed its counts, never the feed itself.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class})
@TestPropertySource(locations = "classpath:feed-test.properties")
class FeedResilienceIT {

    private static final Duration EVENTUALLY = Duration.ofSeconds(30);

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @BeforeEach
    void healthyPostService() {
        StubPostService.mode(StubPostService.Mode.OK);
        circuitBreakers.circuitBreaker("post-service").reset();
    }

    @AfterEach
    void restore() {
        healthyPostService();
    }

    @Test
    void aFeedPage_carriesCounts_asTheReaderSeesThem() {
        String liker = "liker" + UUID.randomUUID().toString().substring(0, 8);
        String other = unique("reader");
        String author = unique("author");
        follow(liker, author);
        follow(other, author);
        String postId = postAndAwait(author, liker);
        await().atMost(EVENTUALLY).until(() -> inFeed(other, postId));

        JsonNode item = feed(liker).get("items").get(0);
        assertThat(item.get("postId").asText()).isEqualTo(postId);
        assertThat(item.get("likeCount").asLong()).isEqualTo(7);
        assertThat(item.get("commentCount").asLong()).isEqualTo(2);
        assertThat(item.get("likedByMe").asBoolean()).isTrue();
        // post-service decides likedByMe from the id feed-service passes on
        assertThat(StubPostService.lastViewer()).isEqualTo(liker);

        assertThat(feed(other).get("items").get(0).get("likedByMe").asBoolean()).isFalse();
    }

    /** The 500 ms read timeout bounds the wait; a timed-out call is not retried, so it is not doubled. */
    @Test
    void aSlowPostService_costsAFeedPageAtMostItsTimeout_andThePageComesWithoutCounts() {
        String reader = unique("reader"), author = unique("author");
        follow(reader, author);
        postAndAwait(author, reader);
        feed(reader); // the timeline is cached, so what remains is the stats call
        StubPostService.mode(StubPostService.Mode.SLOW);
        double timeouts = outcomes("timeout");
        int hits = StubPostService.hits();

        long start = System.nanoTime();
        JsonNode item = feed(reader).get("items").get(0);
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(took).isLessThan(Duration.ofMillis(1_200));
        assertThat(item.get("caption").asText()).isNotBlank();
        assertThat(item.get("likeCount").isNull()).isTrue();
        assertThat(item.get("likedByMe").isNull()).isTrue();
        assertThat(outcomes("timeout")).isEqualTo(timeouts + 1);
        assertThat(StubPostService.hits()).isEqualTo(hits + 1);
    }

    /**
     * 503 means "not now": one more try. A 500 is a bug that fails the same way again: no retry.
     * After 10 failed calls the breaker opens, and post-service is left alone while the feed still works.
     */
    @Test
    void aFailingPostService_isRetriedOnlyWhenThatCanHelp_thenLeftAloneByTheBreaker() {
        String reader = unique("reader"), author = unique("author");
        follow(reader, author);
        postAndAwait(author, reader);

        StubPostService.mode(StubPostService.Mode.UNAVAILABLE);
        int hits = StubPostService.hits();
        feed(reader);
        assertThat(StubPostService.hits()).isEqualTo(hits + 2);

        StubPostService.mode(StubPostService.Mode.ERROR);
        hits = StubPostService.hits();
        feed(reader);
        assertThat(StubPostService.hits()).isEqualTo(hits + 1);

        for (int i = 0; i < 8; i++) {
            assertThat(feed(reader).get("items").get(0).get("likeCount").isNull()).isTrue();
        }
        assertThat(circuitBreakers.circuitBreaker("post-service").getState()).isEqualTo(CircuitBreaker.State.OPEN);

        hits = StubPostService.hits();
        double refused = outcomes("breaker_open");
        for (int i = 0; i < 3; i++) {
            JsonNode page = feed(reader);
            assertThat(page.get("items")).hasSize(1);
        }
        assertThat(StubPostService.hits()).isEqualTo(hits);
        assertThat(outcomes("breaker_open")).isEqualTo(refused + 3);
    }

    /**
     * 40 feed requests at once against a post-service that takes 400 ms: only 20 may wait on it at a
     * time, so the rest are served at once, without counts, instead of taking more threads.
     */
    @Test
    void aSlowPostService_canHoldOnlyTwentyRequestsAtOnce() throws Exception {
        String reader = unique("reader"), author = unique("author");
        follow(reader, author);
        postAndAwait(author, reader);
        feed(reader);
        StubPostService.mode(StubPostService.Mode.SLOWISH);
        double rejected = outcomes("bulkhead_full");

        ExecutorService pool = Executors.newFixedThreadPool(40);
        try {
            List<CompletableFuture<JsonNode>> pages = IntStream.range(0, 40)
                    .mapToObj(i -> CompletableFuture.supplyAsync(() -> feed(reader), pool)).toList();
            for (CompletableFuture<JsonNode> page : pages) {
                assertThat(page.get().get("items")).hasSize(1);
            }
        } finally {
            pool.shutdown();
        }

        assertThat(outcomes("bulkhead_full")).isGreaterThan(rejected);
    }

    private void follow(String fan, String author) {
        kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan, author));
        await().atMost(EVENTUALLY).until(() ->
                mongo.exists(query(where("authorId").is(author).and("followerId").is(fan)), FollowEdge.class));
    }

    private String postAndAwait(String author, String fan) {
        String postId = new ObjectId().toHexString();
        kafkaTemplate.send(Topics.POST_EVENTS, postId, new PostCreatedEvent(postId, author, "post " + postId, Instant.now().toString()));
        await().atMost(EVENTUALLY).until(() -> inFeed(fan, postId));
        return postId;
    }

    private boolean inFeed(String fan, String postId) {
        return mongo.exists(query(where("userId").is(fan).and("postId").is(postId)), FeedEntity.class);
    }

    private JsonNode feed(String userId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(GatewayHeaders.USER_ID, userId);
        headers.set(GatewayHeaders.USER_NAME, userId);
        var response = http.exchange("/api/feed?limit=20", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertThat(response.getStatusCode().value()).as(String.valueOf(response.getBody())).isEqualTo(200);
        return response.getBody();
    }

    private double outcomes(String outcome) {
        Counter counter = meterRegistry.find("feed.post.stats").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }
}
