package com.pramod.follow;

import com.fasterxml.jackson.databind.JsonNode;
import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.Topics;
import com.pramod.common.security.GatewayHeaders;
import com.pramod.follow.entities.FollowEntity;
import com.pramod.testsupport.KafkaTopicReader;
import com.pramod.testsupport.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.testcontainers.kafka.KafkaContainer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/** The follow graph against real MongoDB indexes and a real Kafka broker. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class FollowGraphIT {

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private KafkaContainer kafka;

    @Test
    void concurrentFollowsOfOnePair_storeOneEdge_andPublishOneEvent() throws Exception {
        String fan = unique("fan"), star = unique("star");
        int attempts = 8;
        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<HttpStatus>> results = new ArrayList<>();
        for (int i = 0; i < attempts; i++) {
            results.add(pool.submit(() -> {
                start.await();
                return HttpStatus.valueOf(follow(fan, star).value());
            }));
        }
        start.countDown();
        for (Future<HttpStatus> result : results) {
            assertThat(result.get()).isEqualTo(HttpStatus.NO_CONTENT); // idempotent: every attempt succeeds
        }
        pool.shutdown();

        assertThat(mongo.count(query(where("followerId").is(fan).and("followingId").is(star)), FollowEntity.class))
                .isEqualTo(1);
        try (KafkaTopicReader reader = new KafkaTopicReader(kafka.getBootstrapServers(), Topics.FOLLOW_EVENTS)) {
            var events = reader.await(r -> r.value().contains(fan) && r.value().contains(star), 1,
                    Duration.ofSeconds(20), Duration.ofSeconds(2));
            assertThat(events).as("follow.created events for one edge").hasSize(1);
            assertThat(events.get(0).key()).as("keyed by the followed user").isEqualTo(star);
        }
    }

    @Test
    void followThenUnfollow_arriveInOrder_onOnePartition() {
        String fan = unique("fan"), star = unique("star");

        assertThat(follow(fan, star)).isEqualTo(HttpStatus.NO_CONTENT);
        http.exchange("/api/follow/" + star, HttpMethod.DELETE, as(fan), Void.class);

        try (KafkaTopicReader reader = new KafkaTopicReader(kafka.getBootstrapServers(), Topics.FOLLOW_EVENTS)) {
            var events = reader.await(r -> star.equals(r.key()) && r.value().contains(fan), 2,
                    Duration.ofSeconds(20), Duration.ofSeconds(1));
            // On two topics, a consumer could apply the unfollow first and keep a follower that left
            assertThat(events).extracting(r -> EventHeaders.value(r.headers(), EventHeaders.TYPE))
                    .containsExactly("follow.created", "follow.deleted");
            assertThat(events.get(1).partition()).isEqualTo(events.get(0).partition());
        }
    }

    @Test
    void followers_walkInPagesNewestFirst_withoutGapsOrRepeats() {
        String star = unique("star");
        List<String> fans = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String fan = unique("fan" + i);
            fans.add(0, fan); // newest first
            assertThat(follow(fan, star)).isEqualTo(HttpStatus.NO_CONTENT);
            pauseOneMillisecond(); // distinct createdAt values, so the expected order is unambiguous
        }

        List<String> walked = new ArrayList<>();
        int pages = 0;
        String cursor = null;
        do {
            String url = "/api/follow/followers/" + star + "?limit=2" + (cursor == null ? "" : "&cursor=" + cursor);
            JsonNode page = http.exchange(url, HttpMethod.GET, as(star), JsonNode.class).getBody();
            page.get("items").forEach(item -> walked.add(item.get("userId").asText()));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
            pages++;
        } while (cursor != null);

        assertThat(pages).isEqualTo(3);
        assertThat(walked).containsExactlyElementsOf(fans);
    }

    @Test
    void manyPeopleFollowingOneUserAtOnce_areAllCounted_andAnUnfollowIsTakenOff() throws Exception {
        String star = unique("star");
        int fans = 40;
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<HttpStatus>> results = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < fans; i++) {
            String fan = unique("fan" + i);
            names.add(fan);
            results.add(pool.submit(() -> {
                start.await();
                return follow(fan, star);
            }));
        }
        start.countDown();
        for (Future<HttpStatus> result : results) {
            assertThat(result.get()).isEqualTo(HttpStatus.NO_CONTENT);
        }
        pool.shutdown();
        assertThat(follow(names.get(0), star)).isEqualTo(HttpStatus.NO_CONTENT); // a repeat counts nothing

        // Applied from follow.events by follow-service's own consumer, a moment after the requests
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(counts(star).get("followers").asLong()).isEqualTo(fans));
        assertThat(counts(names.get(0)).get("following").asLong()).isEqualTo(1);

        http.exchange("/api/follow/" + star, HttpMethod.DELETE, as(names.get(0)), Void.class);
        http.exchange("/api/follow/" + star, HttpMethod.DELETE, as(names.get(0)), Void.class);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(counts(star).get("followers").asLong()).isEqualTo(fans - 1);
            assertThat(counts(names.get(0)).get("following").asLong()).isZero();
        });
    }

    @Test
    void someoneNobodyFollows_hasZeroCounts() {
        JsonNode counts = counts(unique("nobody"));
        assertThat(counts.get("followers").asLong()).isZero();
        assertThat(counts.get("following").asLong()).isZero();
    }

    @Test
    void startup_createsTheUniqueEdgeIndexAndBothListIndexes() {
        List<IndexInfo> indexes = mongo.indexOps(FollowEntity.class).getIndexInfo();

        assertThat(indexes).extracting(IndexInfo::getName)
                .contains("unique_edge", "following_newest_first", "followers_newest_first");
        assertThat(indexes).filteredOn(i -> i.getName().equals("unique_edge")).allMatch(IndexInfo::isUnique);
    }

    private HttpStatus follow(String follower, String following) {
        return HttpStatus.valueOf(http.exchange("/api/follow/" + following, HttpMethod.POST, as(follower), Void.class)
                .getStatusCode().value());
    }

    private JsonNode counts(String userId) {
        return http.exchange("/api/follow/counts/" + userId, HttpMethod.GET, as(userId), JsonNode.class).getBody();
    }

    /** What the gateway would forward after validating the caller's JWT. */
    private static HttpEntity<Void> as(String userId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(GatewayHeaders.USER_ID, userId);
        headers.set(GatewayHeaders.USER_NAME, userId);
        return new HttpEntity<>(headers);
    }

    private static void pauseOneMillisecond() {
        try {
            Thread.sleep(2);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }
}
