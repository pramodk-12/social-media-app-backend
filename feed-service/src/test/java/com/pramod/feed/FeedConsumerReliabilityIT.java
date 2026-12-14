package com.pramod.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.pramod.common.consumer.DeadLetterReplayer;
import com.pramod.common.events.DomainEvent;
import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.events.Topics;
import com.pramod.feed.entities.FeedEntity;
import com.pramod.feed.entities.FollowEdge;
import com.pramod.feed.services.FeedService;
import com.pramod.testsupport.KafkaTopicReader;
import com.pramod.testsupport.RedisTestcontainersConfiguration;
import com.pramod.testsupport.TestcontainersConfiguration;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.testcontainers.kafka.KafkaContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * At-least-once delivery from the consumer's side: duplicates, concurrent updates, bad bytes,
 * dead-letter replay and events replayed after the event that made them obsolete.
 */
@AutoConfigureObservability
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class})
@TestPropertySource(locations = "classpath:feed-test.properties")
class FeedConsumerReliabilityIT {

    private static final Duration EVENTUALLY = Duration.ofSeconds(30);
    private static final String FEED_GROUP = "feed-service-group";

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private KafkaContainer kafka;
    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Autowired
    private FeedService feedService;
    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void redeliveredPostCreated_leavesOneCopyPerFollower() {
        String author = unique("author");
        List<String> fans = List.of(unique("fan"), unique("fan"), unique("fan"));
        fans.forEach(fan -> kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan, author)));
        await().atMost(EVENTUALLY).until(() -> followers(author).containsAll(fans));

        String postId = new ObjectId().toHexString();
        PostCreatedEvent post = new PostCreatedEvent(postId, author, "once", Instant.now().toString());
        double duplicatesBefore = skipped("post.created", "duplicate");
        kafkaTemplate.send(Topics.POST_EVENTS, postId, post);
        kafkaTemplate.send(Topics.POST_EVENTS, postId, post);

        await().atMost(EVENTUALLY).until(() -> skipped("post.created", "duplicate") > duplicatesBefore);
        assertThat(mongo.count(query(where("postId").is(postId)), FeedEntity.class)).isEqualTo(3);
    }

    @Test
    void redeliveredFollow_addsTheFollowerOnce() {
        String fan = unique("fan"), author = unique("author");
        double duplicatesBefore = skipped("follow.created", "duplicate");

        kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan, author));
        kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan, author));

        await().atMost(EVENTUALLY).until(() -> skipped("follow.created", "duplicate") > duplicatesBefore);
        assertThat(followers(author)).containsExactly(fan);
    }

    /**
     * What Kafka's per-key ordering does not cover: during a rebalance two consumers can briefly work
     * on one partition. Read-modify-save lost followers here once; a row per follow, upserted, keeps
     * every one.
     */
    @Test
    void concurrentFollowsOfOneAuthor_keepEveryFollower() throws Exception {
        String author = unique("author");
        List<String> fans = IntStream.range(0, 32).mapToObj(i -> unique("fan")).toList();

        try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
            List<Future<?>> follows = fans.stream()
                    .map(fan -> pool.submit(() -> feedService.addFollower(new FollowCreatedEvent(fan, author))))
                    .<Future<?>>map(f -> f)
                    .toList();
            for (Future<?> follow : follows) {
                follow.get();
            }
        }

        // One row per follow, each exactly once: the unique (author, follower) index absorbs any repeat
        assertThat(followers(author)).containsExactlyInAnyOrderElementsOf(fans);
    }

    @Test
    void bytesThatAreNotAnEvent_goStraightToTheDeadLetterTopic_asTheyWere_andTheNextEventStillArrives() {
        String fan = unique("fan"), author = unique("author");
        kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan, author));
        await().atMost(EVENTUALLY).until(() -> followers(author).contains(fan));

        String key = new ObjectId().toHexString(), garbage = "{not json " + UUID.randomUUID();
        try (KafkaProducer<String, String> raw = rawProducer()) {
            ProducerRecord<String, String> record = new ProducerRecord<>(Topics.POST_EVENTS, key, garbage);
            // Claims to be a post.created, so the failure is in the JSON itself, not a missing type
            record.headers().add("__TypeId__", PostCreatedEvent.class.getName().getBytes(StandardCharsets.UTF_8));
            raw.send(record);
        }
        String goodId = key;
        kafkaTemplate.send(Topics.POST_EVENTS, key, new PostCreatedEvent(goodId, author, "after the garbage", Instant.now().toString()));

        try (KafkaTopicReader dlq = new KafkaTopicReader(kafka.getBootstrapServers(), Topics.deadLetter(Topics.POST_EVENTS))) {
            ConsumerRecord<String, String> deadLetter =
                    dlq.await(r -> garbage.equals(r.value()), 1, EVENTUALLY, Duration.ZERO).get(0);
            assertThat(header(deadLetter, KafkaHeaders.DLT_EXCEPTION_FQCN) + header(deadLetter, KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN))
                    .contains("DeserializationException");
            assertThat(header(deadLetter, KafkaHeaders.DLT_ORIGINAL_CONSUMER_GROUP)).isEqualTo(FEED_GROUP);
            // Parked with its type, so a fixed consumer could read it on replay
            assertThat(header(deadLetter, "__TypeId__")).isEqualTo(PostCreatedEvent.class.getName());
            // Not retried: a data failure is dead-lettered on the first attempt, not after 3.5 s of retries
            long sentAt = Long.parseLong(header(deadLetter, KafkaHeaders.DLT_ORIGINAL_TIMESTAMP, true));
            assertThat(deadLetter.timestamp() - sentAt).isLessThan(2_500);
        }
        await().atMost(EVENTUALLY).until(() ->
                mongo.exists(query(where("userId").is(fan).and("postId").is(goodId)), FeedEntity.class));
    }

    /**
     * A dead letter whose cause has been fixed is sent back to its topic and applied. Simulated by
     * writing a valid event to the dead-letter topic the way the error handler would have.
     */
    @Test
    void replay_resendsThisServicesDeadLetters_once_andLeavesOtherServicesAlone() {
        String fan = unique("fan"), author = unique("author");
        kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan, author));
        await().atMost(EVENTUALLY).until(() -> followers(author).contains(fan));

        String ours = new ObjectId().toHexString(), theirs = new ObjectId().toHexString();
        deadLetter(Topics.POST_EVENTS, ours, new PostCreatedEvent(ours, author, "replay me", Instant.now().toString()), FEED_GROUP);
        deadLetter(Topics.POST_EVENTS, theirs, new PostCreatedEvent(theirs, author, "not ours", Instant.now().toString()), "some-other-group");

        JsonNode first = replay(Topics.POST_EVENTS);
        assertThat(first.get("replayed").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(first.get("leftToOtherServices").asInt()).isGreaterThanOrEqualTo(1);
        await().atMost(EVENTUALLY).until(() ->
                mongo.exists(query(where("userId").is(fan).and("postId").is(ours)), FeedEntity.class));

        replay(Topics.POST_EVENTS);
        try (KafkaTopicReader topic = new KafkaTopicReader(kafka.getBootstrapServers(), Topics.POST_EVENTS)) {
            var resent = topic.await(r -> r.key() != null && r.key().equals(ours), 1, EVENTUALLY, Duration.ofSeconds(2));
            assertThat(resent).as("resent once, however often replay runs").hasSize(1);
            assertThat(header(resent.get(0), DeadLetterReplayer.REPLAYED_FROM)).isEqualTo(Topics.deadLetter(Topics.POST_EVENTS));
            assertThat(header(resent.get(0), EventHeaders.ID)).isEqualTo("id-" + ours);
            assertThat(resent.get(0).headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_FQCN)).isNull();
            assertThat(topic.await(r -> theirs.equals(r.key()), 1, Duration.ofSeconds(1), Duration.ZERO)).isEmpty();
        }
        assertThat(mongo.exists(query(where("postId").is(theirs)), FeedEntity.class)).isFalse();
    }

    /**
     * Replay puts an old event behind newer ones for the same key. A post's create replayed after its
     * delete must not copy the deleted post back into feeds.
     */
    @Test
    void createReplayedAfterTheDelete_isStale_andTheDeletedPostStaysOutOfFeeds() {
        String fan = unique("fan"), author = unique("author");
        kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan, author));
        await().atMost(EVENTUALLY).until(() -> followers(author).contains(fan));

        String postId = new ObjectId().toHexString();
        PostCreatedEvent created = new PostCreatedEvent(postId, author, "short-lived", Instant.now().toString());
        kafkaTemplate.send(Topics.POST_EVENTS, postId, created);
        await().atMost(EVENTUALLY).until(() -> mongo.exists(query(where("postId").is(postId)), FeedEntity.class));
        kafkaTemplate.send(Topics.POST_EVENTS, postId, new PostDeletedEvent(postId, author, Instant.now().toString()));
        await().atMost(EVENTUALLY).until(() -> !mongo.exists(query(where("postId").is(postId)), FeedEntity.class));

        double staleBefore = skipped("post.created", "stale");
        deadLetter(Topics.POST_EVENTS, postId, created, FEED_GROUP);
        replay(Topics.POST_EVENTS);

        await().atMost(EVENTUALLY).until(() -> skipped("post.created", "stale") > staleBefore);
        assertThat(mongo.exists(query(where("postId").is(postId)), FeedEntity.class)).isFalse();
    }

    @Test
    void deadLettersEndpoint_onlyReplaysTopicsThisServiceConsumes() {
        var response = http.postForEntity("/actuator/deadletters/" + Topics.USER_EVENTS, null, String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        JsonNode waiting = http.getForObject("/actuator/deadletters", JsonNode.class);
        assertThat(waiting.has(Topics.deadLetter(Topics.POST_EVENTS))).isTrue();
        assertThat(waiting.has(Topics.deadLetter(Topics.FOLLOW_EVENTS))).isTrue();
    }

    /** A dead letter as the error handler writes it: original key, value, headers, plus the failing group. */
    private void deadLetter(String topic, String key, DomainEvent event, String failedGroup) {
        ProducerRecord<String, Object> record = new ProducerRecord<>(Topics.deadLetter(topic), key, event);
        record.headers().add(EventHeaders.ID, ("id-" + key).getBytes(StandardCharsets.UTF_8));
        record.headers().add(EventHeaders.TYPE, event.eventType().getBytes(StandardCharsets.UTF_8));
        record.headers().add(KafkaHeaders.DLT_ORIGINAL_CONSUMER_GROUP, failedGroup.getBytes(StandardCharsets.UTF_8));
        record.headers().add(KafkaHeaders.DLT_ORIGINAL_TOPIC, topic.getBytes(StandardCharsets.UTF_8));
        record.headers().add(KafkaHeaders.DLT_EXCEPTION_FQCN, "java.lang.IllegalStateException".getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(record).join();
    }

    private JsonNode replay(String topic) {
        var response = http.postForEntity("/actuator/deadletters/" + topic, null, JsonNode.class);
        assertThat(response.getStatusCode().is2xxSuccessful()).as("replay: " + response.getBody()).isTrue();
        return response.getBody();
    }

    private double skipped(String type, String reason) {
        Counter counter = meterRegistry.find("events.skipped").tags("type", type, "reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }

    private List<String> followers(String author) {
        return mongo.find(query(where("authorId").is(author)), FollowEdge.class).stream().map(FollowEdge::getFollowerId).toList();
    }

    private KafkaProducer<String, String> rawProducer() {
        return new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class));
    }

    private static String header(ConsumerRecord<?, ?> record, String name) {
        return header(record, name, false);
    }

    /** Spring writes some dead-letter headers as text and the timestamps as 8-byte longs. */
    private static String header(ConsumerRecord<?, ?> record, String name, boolean isLong) {
        var header = record.headers().lastHeader(name);
        if (header == null) {
            return "";
        }
        return isLong ? String.valueOf(java.nio.ByteBuffer.wrap(header.value()).getLong())
                : new String(header.value(), StandardCharsets.UTF_8);
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }
}
