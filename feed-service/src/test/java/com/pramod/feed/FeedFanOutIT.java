package com.pramod.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.security.GatewayHeaders;
import com.pramod.feed.entities.FeedEntity;
import com.pramod.feed.entities.FollowCache;
import com.pramod.testsupport.KafkaTopicReader;
import com.pramod.testsupport.TestcontainersConfiguration;
import org.bson.types.ObjectId;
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
import org.testcontainers.kafka.KafkaContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/** Fan-out on write, driven by real events through a real Kafka broker. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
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

        kafkaTemplate.send("follow.created", new FollowCreatedEvent(fan, author));
        await().atMost(EVENTUALLY).until(() -> followers(author).contains(fan));

        kafkaTemplate.send("post.created", postId, new PostCreatedEvent(postId, author, "fresh post", Instant.now().toString()));
        await().atMost(EVENTUALLY).until(() ->
                mongo.exists(query(where("userId").is(fan).and("postId").is(postId)), FeedEntity.class));

        JsonNode feed = http.exchange("/api/feed", HttpMethod.GET, as(fan), JsonNode.class).getBody();
        assertThat(feed.get("items").get(0).get("postId").asText()).isEqualTo(postId);
        assertThat(feed.get("items").get(0).get("authorId").asText()).isEqualTo(author);
    }

    @Test
    void poisonEvent_isRetriedThenDeadLettered_andDoesNotBlockTheEventsBehindIt() {
        String fan = unique("fan"), author = unique("author");
        String poisonId = new ObjectId().toHexString(), goodId = new ObjectId().toHexString();
        kafkaTemplate.send("follow.created", new FollowCreatedEvent(fan, author));
        await().atMost(EVENTUALLY).until(() -> followers(author).contains(fan));

        // An unparseable timestamp fails processing every time: 3 retries 2 s apart, then the DLQ
        kafkaTemplate.send("post.created", poisonId, new PostCreatedEvent(poisonId, author, "poison", "not-a-date"));
        kafkaTemplate.send("post.created", goodId, new PostCreatedEvent(goodId, author, "good", Instant.now().toString()));

        try (KafkaTopicReader dlq = new KafkaTopicReader(kafka.getBootstrapServers(), "post.created.dlq")) {
            assertThat(dlq.await(r -> r.value().contains(poisonId), 1, EVENTUALLY, Duration.ZERO)).hasSize(1);
        }
        await().atMost(EVENTUALLY).until(() ->
                mongo.exists(query(where("userId").is(fan).and("postId").is(goodId)), FeedEntity.class));
        assertThat(mongo.exists(query(where("postId").is(poisonId)), FeedEntity.class)).isFalse();
    }

    private java.util.List<String> followers(String author) {
        FollowCache cache = mongo.findOne(query(where("userId").is(author)), FollowCache.class);
        return cache == null ? java.util.List.of() : cache.getFollowers();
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
