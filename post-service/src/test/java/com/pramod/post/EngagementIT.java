package com.pramod.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.PostLikedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.outbox.OutboxEvent;
import com.pramod.common.security.GatewayHeaders;
import com.pramod.post.controllers.CommentController;
import com.pramod.post.entities.CommentEntity;
import com.pramod.post.entities.LikeEntity;
import com.pramod.post.entities.PostEntity;
import com.pramod.testsupport.TestcontainersConfiguration;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Likes, comments and their counters against a real MongoDB replica set (transactions, unique
 * indexes, write conflicts) and a real Kafka broker: the counters and the cleanup after a post is
 * deleted run when post-service reads its own events back.
 * <p>
 * The cleanup batch is set to 7 so that removing 20 likes takes several batches.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"post.upload.dir=target/it-uploads", "engagement.cleanup.batch-size=7"})
@Import(TestcontainersConfiguration.class)
class EngagementIT {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13, 'I', 'H', 'D', 'R'};
    private static final Duration EVENTUALLY = Duration.ofSeconds(30);

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void manyPeopleLikingOnePostAtOnce_countsEveryLikeExactlyOnce() throws Exception {
        String postId = createPost(unique("star"));
        int likers = 100;

        List<HttpStatus> statuses = concurrently(32, likers, i -> like(postId, "fan-" + i + "-" + postId));

        assertThat(statuses).containsOnly(HttpStatus.NO_CONTENT);
        // Counted by post-service's own consumer, one event at a time per post: no request conflicts
        eventually(() -> assertThat(post(postId).getLikeCount()).isEqualTo(likers));
        assertThat(mongo.count(query(where("postId").is(postId)), LikeEntity.class)).isEqualTo(likers);
        assertThat(outboxEvents(postId, "post.liked")).isEqualTo(likers);
    }

    @Test
    void likingTwiceAndUnlikingTwice_changesTheCountOnce_andAnnouncesEachChangeOnce() {
        String author = unique("author"), fan = unique("fan");
        String postId = createPost(author);

        concurrentlyAssertAll(8, () -> like(postId, fan)); // a double tap, from eight threads
        eventually(() -> assertThat(post(postId).getLikeCount()).isEqualTo(1));
        assertThat(outboxEvents(postId, "post.liked")).isEqualTo(1);
        assertThat(get("/api/posts/" + postId, fan).get("likedByMe").asBoolean()).isTrue();
        assertThat(get("/api/posts/" + postId, author).get("likedByMe").asBoolean()).isFalse();

        assertThat(unlike(postId, fan)).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(unlike(postId, fan)).isEqualTo(HttpStatus.NO_CONTENT);
        eventually(() -> assertThat(post(postId).getLikeCount()).isZero());
        assertThat(outboxEvents(postId, "post.unliked")).isEqualTo(1);
        assertThat(get("/api/posts/" + postId, fan).get("likedByMe").asBoolean()).isFalse();
    }

    @Test
    void likingAPostThatDoesNotExist_is404_andLeavesNoLike() {
        String postId = "missing-" + UUID.randomUUID();
        assertThat(like(postId, unique("fan"))).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(mongo.count(query(where("postId").is(postId)), LikeEntity.class)).isZero();
    }

    @Test
    void aRetriedComment_withTheSameIdempotencyKey_isPostedOnce() {
        String postId = createPost(unique("author")), fan = unique("fan"), key = UUID.randomUUID().toString();

        ResponseEntity<JsonNode> first = comment(postId, fan, "first!", key);
        ResponseEntity<JsonNode> retry = comment(postId, fan, "first!", key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(first.getHeaders().getFirst(CommentController.IDEMPOTENT_REPLAYED)).isEqualTo("false");
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getHeaders().getFirst(CommentController.IDEMPOTENT_REPLAYED)).isEqualTo("true");
        assertThat(retry.getBody().get("id").asText()).isEqualTo(first.getBody().get("id").asText());
        eventually(() -> assertThat(post(postId).getCommentCount()).isEqualTo(1));
        assertThat(outboxEvents(postId, "comment.created")).isEqualTo(1);

        // The same key for other words is a client bug, not a retry
        assertThat(comment(postId, fan, "something else", key).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        // Without a key, the same words twice are two comments: that may be on purpose
        comment(postId, fan, "again", null);
        comment(postId, fan, "again", null);
        eventually(() -> assertThat(post(postId).getCommentCount()).isEqualTo(3));
    }

    @Test
    void copiesOfOneCommentRacingEachOther_withOneKey_allGetTheSameComment() throws Exception {
        String postId = createPost(unique("author")), fan = unique("fan"), key = UUID.randomUUID().toString();

        List<String> ids = concurrently(8, 8, i -> comment(postId, fan, "racing", key).getBody().get("id").asText());

        assertThat(ids).hasSize(8).containsOnly(ids.get(0));
        assertThat(mongo.count(query(where("postId").is(postId)), CommentEntity.class)).isEqualTo(1);
        eventually(() -> assertThat(post(postId).getCommentCount()).isEqualTo(1));
    }

    @Test
    void aComment_canBeDeletedByItsAuthorOrThePostOwner_butNotByAStranger() {
        String author = unique("author"), fan = unique("fan");
        String postId = createPost(author);
        String byFan = comment(postId, fan, "nice", null).getBody().get("id").asText();
        String another = comment(postId, fan, "very nice", null).getBody().get("id").asText();

        assertThat(deleteComment(postId, byFan, unique("stranger"))).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(deleteComment(postId, byFan, fan)).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(deleteComment(postId, another, author)).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(deleteComment(postId, another, author)).isEqualTo(HttpStatus.NOT_FOUND);

        assertThat(outboxEvents(postId, "comment.deleted")).isEqualTo(2);
        eventually(() -> assertThat(post(postId).getCommentCount()).isZero());
        assertThat(get("/api/posts/" + postId + "/comments", fan).get("items")).isEmpty();
    }

    @Test
    void anInvalidComment_isRejected() {
        String postId = createPost(unique("author")), fan = unique("fan");
        assertThat(comment(postId, fan, " ", null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(comment(postId, fan, "x".repeat(1001), null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(comment(postId, fan, "ok", "k".repeat(256)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(post(postId).getCommentCount()).isZero();
    }

    @Test
    void deletingAPost_removesItsLikesAndComments_inBatches_afterTheDeleteCommits() {
        String author = unique("author");
        String postId = createPost(author);
        for (int i = 0; i < 20; i++) {
            like(postId, "fan-" + i);
        }
        for (int i = 0; i < 9; i++) {
            comment(postId, "fan-" + i, "comment " + i, null);
        }

        ResponseEntity<Void> deleted = http.exchange("/api/posts/" + postId, HttpMethod.DELETE,
                new HttpEntity<>(identity(author)), Void.class);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        await().atMost(EVENTUALLY).untilAsserted(() -> {
            assertThat(mongo.count(query(where("postId").is(postId)), LikeEntity.class)).isZero();
            assertThat(mongo.count(query(where("postId").is(postId)), CommentEntity.class)).isZero();
        });
        assertThat(like(postId, unique("late"))).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void statsForAPage_comeInTheOrderAsked_withoutPostsThatAreGone() {
        String author = unique("author"), fan = unique("fan");
        String a = createPost(author), b = createPost(author);
        like(a, fan);
        like(a, author);
        comment(b, fan, "hi", null);

        eventually(() -> assertThat(post(a).getLikeCount()).isEqualTo(2));
        eventually(() -> assertThat(post(b).getCommentCount()).isEqualTo(1));
        JsonNode stats = get("/api/posts/stats?ids=" + b + ",missing," + a, fan);

        assertThat(stats).hasSize(2);
        assertThat(stats.get(0).get("postId").asText()).isEqualTo(b);
        assertThat(stats.get(0).get("commentCount").asLong()).isEqualTo(1);
        assertThat(stats.get(0).get("likedByMe").asBoolean()).isFalse();
        assertThat(stats.get(1).get("postId").asText()).isEqualTo(a);
        assertThat(stats.get(1).get("likeCount").asLong()).isEqualTo(2);
        assertThat(stats.get(1).get("likedByMe").asBoolean()).isTrue();

        JsonNode page = get("/api/posts/user/" + author, fan);
        assertThat(page.get("items")).extracting(p -> p.get("likedByMe").asBoolean()).containsExactlyInAnyOrder(false, true);
    }

    @Test
    void aRedeliveredLikeEvent_isCountedOnce() {
        String author = unique("author"), fan = unique("fan");
        String postId = createPost(author);
        like(postId, fan);
        eventually(() -> assertThat(post(postId).getLikeCount()).isEqualTo(1));

        // The same post.liked again, with its original ce_id: a redelivery or a dead-letter replay
        OutboxEvent row = mongo.findOne(query(where("messageKey").is(postId).and("eventType").is("post.liked")),
                OutboxEvent.class);
        ProducerRecord<String, Object> again = new ProducerRecord<>(Topics.POST_EVENTS, postId,
                new PostLikedEvent(postId, fan, author, row.getCreatedAt().toString()));
        again.headers().add(EventHeaders.ID, row.getEventId().getBytes(StandardCharsets.UTF_8));
        double duplicatesBefore = skipped("post.liked");
        kafkaTemplate.send(again).join();

        eventually(() -> assertThat(skipped("post.liked")).isGreaterThan(duplicatesBefore));
        assertThat(post(postId).getLikeCount()).isEqualTo(1);
    }

    // --- helpers ---

    private static void eventually(Runnable assertion) {
        await().atMost(EVENTUALLY).untilAsserted(assertion::run);
    }

    private double skipped(String type) {
        Counter counter = meterRegistry.find("events.skipped").tags("type", type, "reason", "duplicate").counter();
        return counter == null ? 0 : counter.count();
    }

    private interface Task<T> {
        T run(int i) throws Exception;
    }

    private static <T> List<T> concurrently(int threads, int tasks, Task<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (int i = 0; i < tasks; i++) {
            int n = i;
            futures.add(pool.submit(() -> {
                start.await();
                return task.run(n);
            }));
        }
        start.countDown();
        List<T> results = new ArrayList<>();
        for (Future<T> future : futures) {
            results.add(future.get());
        }
        pool.shutdown();
        return results;
    }

    private static void concurrentlyAssertAll(int copies, Callable<HttpStatus> call) {
        try {
            assertThat(concurrently(copies, copies, i -> call.call())).containsOnly(HttpStatus.NO_CONTENT);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private String createPost(String author) {
        HttpHeaders headers = identity(author);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("image", new ByteArrayResource(PNG) {
            @Override
            public String getFilename() {
                return "photo.png";
            }
        });
        form.add("caption", "engagement");
        ResponseEntity<JsonNode> created = http.postForEntity("/api/posts", new HttpEntity<>(form, headers), JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return created.getBody().get("id").asText();
    }

    private HttpStatus like(String postId, String userId) {
        return send(HttpMethod.PUT, "/api/posts/" + postId + "/like", userId);
    }

    private HttpStatus unlike(String postId, String userId) {
        return send(HttpMethod.DELETE, "/api/posts/" + postId + "/like", userId);
    }

    private HttpStatus deleteComment(String postId, String commentId, String userId) {
        return send(HttpMethod.DELETE, "/api/posts/" + postId + "/comments/" + commentId, userId);
    }

    private HttpStatus send(HttpMethod method, String url, String userId) {
        return HttpStatus.valueOf(http.exchange(url, method, new HttpEntity<>(identity(userId)), JsonNode.class)
                .getStatusCode().value());
    }

    private ResponseEntity<JsonNode> comment(String postId, String userId, String text, String key) {
        HttpHeaders headers = identity(userId);
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (key != null) {
            headers.set(CommentController.IDEMPOTENCY_KEY, key);
        }
        return http.postForEntity("/api/posts/" + postId + "/comments",
                new HttpEntity<>(Map.of("text", text), headers), JsonNode.class);
    }

    private JsonNode get(String url, String userId) {
        ResponseEntity<JsonNode> response = http.exchange(url, HttpMethod.GET, new HttpEntity<>(identity(userId)), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private PostEntity post(String postId) {
        return mongo.findById(postId, PostEntity.class);
    }

    private long outboxEvents(String postId, String type) {
        return mongo.count(query(where("messageKey").is(postId).and("eventType").is(type)), OutboxEvent.class);
    }

    private static HttpHeaders identity(String userId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(GatewayHeaders.USER_ID, userId);
        headers.set(GatewayHeaders.USER_NAME, userId);
        return headers;
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }
}
