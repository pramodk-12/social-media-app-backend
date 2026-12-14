package com.pramod.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.security.GatewayHeaders;
import com.pramod.feed.entities.FeedEntity;
import com.pramod.feed.entities.FollowEdge;
import com.pramod.testsupport.KafkaTopicReader;
import com.pramod.testsupport.RedisTestcontainersConfiguration;
import com.pramod.testsupport.TestcontainersConfiguration;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.KafkaContainer;

import org.apache.kafka.clients.consumer.ConsumerRecord;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Fan-out on write, driven by real events through a real Kafka broker.
 * Observability is switched on (Spring Boot turns it off in tests) to check traces and metrics too.
 */
@AutoConfigureObservability
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class})
@TestPropertySource(locations = "classpath:feed-test.properties")
class FeedFanOutIT {

    private static final Duration EVENTUALLY = Duration.ofSeconds(30);

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private KafkaContainer kafka;
    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Test
    void postByAFollowedAuthor_appearsInTheFollowersFeed() {
        String fan = unique("fan"), author = unique("author");
        String postId = new ObjectId().toHexString();

        kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan, author));
        await().atMost(EVENTUALLY).until(() -> followers(author).contains(fan));

        kafkaTemplate.send(Topics.POST_EVENTS, postId, new PostCreatedEvent(postId, author, "fresh post", Instant.now().toString()));
        await().atMost(EVENTUALLY).until(() ->
                mongo.exists(query(where("userId").is(fan).and("postId").is(postId)), FeedEntity.class));

        JsonNode feed = http.exchange("/api/feed", HttpMethod.GET, as(fan), JsonNode.class).getBody();
        assertThat(feed.get("items").get(0).get("postId").asText()).isEqualTo(postId);
        assertThat(feed.get("items").get(0).get("authorId").asText()).isEqualTo(author);
    }

    @Test
    void deletedPost_leavesEveryFollowersFeed() {
        String fan1 = unique("fan"), fan2 = unique("fan"), author = unique("author");
        String postId = new ObjectId().toHexString();
        kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan1, author));
        kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan2, author));
        await().atMost(EVENTUALLY).until(() -> followers(author).containsAll(java.util.List.of(fan1, fan2)));

        kafkaTemplate.send(Topics.POST_EVENTS, postId, new PostCreatedEvent(postId, author, "oops", Instant.now().toString()));
        await().atMost(EVENTUALLY).until(() ->
                mongo.count(query(where("postId").is(postId)), FeedEntity.class) == 2);

        kafkaTemplate.send(Topics.POST_EVENTS, postId, new PostDeletedEvent(postId, author, Instant.now().toString()));
        await().atMost(EVENTUALLY).until(() -> !mongo.exists(query(where("postId").is(postId)), FeedEntity.class));
    }

    @Test
    void poisonEvent_isRetriedThenDeadLettered_andDoesNotBlockTheEventsBehindIt() {
        String fan = unique("fan"), author = unique("author");
        String poisonId = new ObjectId().toHexString(), goodId = new ObjectId().toHexString();
        kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan, author));
        await().atMost(EVENTUALLY).until(() -> followers(author).contains(fan));

        // An unparseable timestamp is a data failure: no retry can fix it, so it goes to the DLQ at once.
        // Both under one key, so the good event really is queued behind the poison on its partition
        String key = unique("partition");
        kafkaTemplate.send(Topics.POST_EVENTS, key, new PostCreatedEvent(poisonId, author, "poison", "not-a-date"));
        kafkaTemplate.send(Topics.POST_EVENTS, key, new PostCreatedEvent(goodId, author, "good", Instant.now().toString()));

        String originalTrace;
        try (KafkaTopicReader topic = new KafkaTopicReader(kafka.getBootstrapServers(), Topics.POST_EVENTS)) {
            originalTrace = traceIdOf(topic.await(r -> r.value().contains(poisonId), 1, EVENTUALLY, Duration.ZERO).get(0));
        }
        try (KafkaTopicReader dlq = new KafkaTopicReader(kafka.getBootstrapServers(), Topics.deadLetter(Topics.POST_EVENTS))) {
            var deadLetters = dlq.await(r -> r.value().contains(poisonId), 1, EVENTUALLY, Duration.ZERO);
            assertThat(deadLetters).hasSize(1);
            // The dead letter belongs to the same trace as the event that failed, so it can be traced
            // back to the request that produced it
            assertThat(traceIdOf(deadLetters.get(0))).isEqualTo(originalTrace);
        }
        await().atMost(EVENTUALLY).until(() ->
                mongo.exists(query(where("userId").is(fan).and("postId").is(goodId)), FeedEntity.class));
        assertThat(mongo.exists(query(where("postId").is(poisonId)), FeedEntity.class)).isFalse();

        // What an alert fires on: nothing else about a dead letter is visible from outside
        String metrics = http.getForObject("/actuator/prometheus", String.class);
        assertThat(metrics).containsPattern("kafka_dlq_records_total\\{[^}]*topic=\"post.events\"[^}]*} [1-9]");
        assertThat(metrics).contains("feed_fanout_size_feeds_count{");
    }

    /** The trace id inside a record's W3C traceparent header: 00-{trace id}-{span id}-{flags}. */
    private static String traceIdOf(ConsumerRecord<String, String> record) {
        var header = record.headers().lastHeader("traceparent");
        assertThat(header).as("traceparent header on " + record.topic()).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8).split("-")[1];
    }

    private java.util.List<String> followers(String author) {
        return mongo.find(query(where("authorId").is(author)), FollowEdge.class).stream().map(FollowEdge::getFollowerId).toList();
    }

    /** What the gateway would forward after validating the caller's JWT. */
    private static HttpEntity<Void> as(String userId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(GatewayHeaders.USER_ID, userId);
        headers.set(GatewayHeaders.USER_NAME, userId);
        return new HttpEntity<>(headers);
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }
}
