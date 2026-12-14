package com.pramod.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.security.GatewayHeaders;
import com.pramod.feed.entities.Author;
import com.pramod.feed.entities.DeletedPost;
import com.pramod.feed.entities.FeedEntity;
import com.pramod.feed.entities.FeedPost;
import com.pramod.feed.entities.FollowEdge;
import com.pramod.feed.graph.FollowCacheMigration;
import com.pramod.feed.timeline.TimelineCache;
import com.pramod.feed.timeline.TimelineEntry;
import com.pramod.testsupport.RedisTestcontainersConfiguration;
import com.pramod.testsupport.TestcontainersConfiguration;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Phase 8: timelines cached in Redis, hybrid fan-out, and the post cache, through real Kafka, MongoDB
 * and Redis. feed-test.properties sets the celebrity threshold to 5 followers and keeps 5 entries per
 * cached timeline.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class})
@TestPropertySource(locations = "classpath:feed-test.properties")
class FeedTimelineIT {

    private static final Duration EVENTUALLY = Duration.ofSeconds(30);
    private static final int THRESHOLD = 5;

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private TimelineCache timelineCache;
    @Autowired
    private FollowCacheMigration migration;

    @Test
    void theFirstRead_rebuildsTheTimelineFromMongo_andLaterReadsComeFromRedis() {
        String fan = unique("fan"), author = unique("author");
        follow(fan, author);
        String postId = post(author, Instant.now());
        await().atMost(EVENTUALLY).until(() -> inFeedRows(fan, postId));

        double rebuilds = reads("rebuild"), cached = reads("cache");
        assertThat(postIds(feed(fan, null, 20))).containsExactly(postId);
        assertThat(reads("rebuild")).isEqualTo(rebuilds + 1);

        String key = TimelineCache.home(fan);
        assertThat(redis.opsForZSet().score(key, postId)).isNotNull();
        assertThat(redis.opsForZSet().score(key, "~complete")).isEqualTo(Double.POSITIVE_INFINITY);
        assertThat(redis.getExpire(key)).isPositive();

        assertThat(postIds(feed(fan, null, 20))).containsExactly(postId);
        assertThat(reads("cache")).isEqualTo(cached + 1);
        assertThat(reads("rebuild")).isEqualTo(rebuilds + 1);
    }

    @Test
    void aPostFannedOutToACachedTimeline_isReadFromRedis_withoutARebuild() {
        String fan = unique("fan"), author = unique("author");
        follow(fan, author);
        String first = post(author, Instant.now().minusSeconds(10));
        await().atMost(EVENTUALLY).until(() -> inFeedRows(fan, first));
        feed(fan, null, 20);

        String second = post(author, Instant.now());
        await().atMost(EVENTUALLY).until(() -> redis.opsForZSet().score(TimelineCache.home(fan), second) != null);

        double rebuilds = reads("rebuild");
        assertThat(postIds(feed(fan, null, 20))).containsExactly(second, first);
        assertThat(reads("rebuild")).isEqualTo(rebuilds);
    }

    /**
     * At the threshold the author's posts stop being copied: written once, to their own timeline, and
     * merged into each follower's feed at read time. Someone who follows afterwards sees earlier posts
     * too, and someone who unfollows stops seeing them at once.
     */
    @Test
    void aCelebritysPost_isNotFannedOut_yetReachesEveryFollower_andFollowsAndUnfollowsShowAtOnce() {
        String celebrity = unique("celebrity"), ordinary = unique("author");
        List<String> fans = IntStream.range(0, THRESHOLD).mapToObj(i -> unique("fan")).toList();
        fans.forEach(fan -> follow(fan, celebrity));
        String fan = fans.get(0);
        follow(fan, ordinary);

        double celebrityPosts = counter("feed.celebrity.posts");
        String starPost = post(celebrity, Instant.now().minusSeconds(5));
        await().atMost(EVENTUALLY).until(() -> counter("feed.celebrity.posts") > celebrityPosts);

        assertThat(mongo.findById(celebrity, Author.class).isCelebrity()).isTrue();
        assertThat(mongo.exists(query(where("postId").is(starPost)), FeedEntity.class))
                .as("no follower got a copy").isFalse();
        assertThat(redis.opsForZSet().score(TimelineCache.author(celebrity), starPost)).isNotNull();
        for (String follower : fans) {
            assertThat(postIds(feed(follower, null, 20))).as(follower).containsExactly(starPost);
        }

        // Merged with the ordinary author's fanned-out post, in time order
        String ordinaryPost = post(ordinary, Instant.now());
        await().atMost(EVENTUALLY).until(() -> inFeedRows(fan, ordinaryPost));
        assertThat(postIds(feed(fan, null, 20))).containsExactly(ordinaryPost, starPost);

        String latecomer = unique("fan");
        follow(latecomer, celebrity);
        await().atMost(EVENTUALLY).until(() -> postIds(feed(latecomer, null, 20)).contains(starPost));

        kafkaTemplate.send(Topics.FOLLOW_EVENTS, celebrity, new FollowDeletedEvent(fan, celebrity));
        await().atMost(EVENTUALLY).until(() -> !postIds(feed(fan, null, 20)).contains(starPost));
        assertThat(postIds(feed(fan, null, 20))).containsExactly(ordinaryPost);
    }

    /**
     * 8 fanned-out posts and 4 of a celebrity's, some in the same millisecond, read 3 at a time.
     * Redis keeps 5 entries per timeline, so later pages continue in MongoDB; the merged order must not
     * notice: every post once, newest first, ties by post id.
     */
    @Test
    void pagingThroughAMergedFeed_crossesFromRedisIntoMongo_withoutGapsOrRepeats() {
        String celebrity = unique("celebrity"), ordinary = unique("author");
        List<String> fans = IntStream.range(0, THRESHOLD).mapToObj(i -> unique("fan")).toList();
        fans.forEach(fan -> follow(fan, celebrity));
        String fan = fans.get(0);
        follow(fan, ordinary);

        Instant base = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
        List<TimelineEntry> expected = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Instant at = base.minusSeconds(i);
            expected.add(TimelineEntry.of(post(ordinary, at), at));
        }
        for (int i = 0; i < 4; i++) {
            // Same second as ordinary posts 1, 3, 5, 7: ties broken by post id
            Instant at = base.minusSeconds(2L * i + 1);
            expected.add(TimelineEntry.of(post(celebrity, at), at));
        }
        await().atMost(EVENTUALLY).until(() ->
                mongo.count(query(where("userId").is(fan).and("authorId").is(ordinary)), FeedEntity.class) == 8
                        && mongo.count(query(where("authorId").is(celebrity)), FeedPost.class) == 4);
        expected.sort(TimelineEntry.NEWEST_FIRST);

        double fromDatabase = reads("database");
        List<String> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            JsonNode page = feed(fan, cursor, 3);
            seen.addAll(postIds(page));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
            pages++;
        } while (cursor != null && pages < 10);

        assertThat(seen).containsExactlyElementsOf(expected.stream().map(TimelineEntry::postId).toList());
        assertThat(reads("database")).as("pages past the cached 5 came from MongoDB").isGreaterThan(fromDatabase);
    }

    @Test
    void aDeletedPost_leavesACachedFeedAtOnce_andIsDroppedFromTheCachedTimeline() {
        String fan = unique("fan"), author = unique("author");
        follow(fan, author);
        String kept = post(author, Instant.now().minusSeconds(5));
        String deleted = post(author, Instant.now());
        await().atMost(EVENTUALLY).until(() -> inFeedRows(fan, deleted) && inFeedRows(fan, kept));
        assertThat(postIds(feed(fan, null, 20))).containsExactly(deleted, kept);

        kafkaTemplate.send(Topics.POST_EVENTS, deleted, new PostDeletedEvent(deleted, author, Instant.now().toString()));
        await().atMost(EVENTUALLY).until(() -> mongo.exists(query(where("_id").is(deleted)), DeletedPost.class)
                && "".equals(redis.opsForValue().get("feed:post:" + deleted)));

        assertThat(postIds(feed(fan, null, 20))).containsExactly(kept);
        assertThat(redis.opsForZSet().score(TimelineCache.home(fan), deleted)).as("dropped on read").isNull();
    }

    /** The race a rebuild must survive: a post fanned out while MongoDB was being read for the rebuild. */
    @Test
    void aRebuild_keepsAPostFannedOutWhileItWasReadingMongo() {
        String key = TimelineCache.home(unique("fan"));
        TimelineEntry old = new TimelineEntry(new ObjectId().toHexString(), 1_000);
        TimelineEntry fresh = new TimelineEntry(new ObjectId().toHexString(), 2_000);

        // The rebuild read MongoDB before `fresh` was written; fan-out then added `fresh` to Redis
        timelineCache.addToAll(List.of(key), fresh);
        timelineCache.rebuild(key, List.of(old));

        TimelineCache.Slice slice = timelineCache.read(List.of(key), null, 10).get(key);
        assertThat(slice.complete()).isTrue();
        assertThat(slice.entries()).containsExactly(fresh, old);
    }

    @Test
    void losingEverythingInRedis_losesNothing() {
        String fan = unique("fan"), author = unique("author");
        follow(fan, author);
        String postId = post(author, Instant.now());
        await().atMost(EVENTUALLY).until(() -> inFeedRows(fan, postId));
        List<String> before = postIds(feed(fan, null, 20));

        redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) connection -> {
            connection.serverCommands().flushAll();
            return null;
        });

        assertThat(postIds(feed(fan, null, 20))).isEqualTo(before).containsExactly(postId);
    }

    /** Feed rows written before Phase 8 carry the caption, and there is no FeedPost for them yet. */
    @Test
    void aPostFromBeforePhase8_isReadFromItsOldFeedRow_andSavedOnce() {
        String fan = unique("fan"), author = unique("author"), postId = new ObjectId().toHexString();
        mongo.getCollection("feeds").insertOne(new Document("userId", fan).append("postId", postId)
                .append("authorId", author).append("caption", "from before").append("createdAt", new Date()));

        JsonNode item = feed(fan, null, 20).get("items").get(0);
        assertThat(item.get("postId").asText()).isEqualTo(postId);
        assertThat(item.get("caption").asText()).isEqualTo("from before");
        assertThat(mongo.findById(postId, FeedPost.class)).isNotNull();
    }

    @Test
    void theFollowCacheMigration_movesEveryFollowToARow_andDropsTheOldCollection() {
        String author = unique("author"), a = unique("fan"), b = unique("fan");
        mongo.getCollection("follow_cache").insertOne(new Document("userId", author).append("followers", List.of(a, b)));

        migration.migrate();
        migration.migrate(); // a crash after the copy, before the drop: running again changes nothing

        assertThat(mongo.find(query(where("authorId").is(author)), FollowEdge.class))
                .extracting(FollowEdge::getFollowerId).containsExactlyInAnyOrder(a, b);
        assertThat(mongo.collectionExists("follow_cache")).isFalse();
    }

    private void follow(String fan, String author) {
        kafkaTemplate.send(Topics.FOLLOW_EVENTS, author, new FollowCreatedEvent(fan, author));
        await().atMost(EVENTUALLY).until(() ->
                mongo.exists(query(where("authorId").is(author).and("followerId").is(fan)), FollowEdge.class));
    }

    private String post(String author, Instant at) {
        String postId = new ObjectId().toHexString();
        kafkaTemplate.send(Topics.POST_EVENTS, postId, new PostCreatedEvent(postId, author, "post " + postId, at.toString()));
        return postId;
    }

    private boolean inFeedRows(String fan, String postId) {
        return mongo.exists(query(where("userId").is(fan).and("postId").is(postId)), FeedEntity.class);
    }

    private JsonNode feed(String userId, String cursor, int limit) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(GatewayHeaders.USER_ID, userId);
        headers.set(GatewayHeaders.USER_NAME, userId);
        String url = "/api/feed?limit=" + limit + (cursor == null ? "" : "&cursor=" + cursor);
        var response = http.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertThat(response.getStatusCode().value()).as(String.valueOf(response.getBody())).isEqualTo(200);
        return response.getBody();
    }

    private static List<String> postIds(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(item.get("postId").asText()));
        return ids;
    }

    private double reads(String source) {
        Counter counter = meterRegistry.find("feed.timeline.reads").tag("source", source).counter();
        return counter == null ? 0 : counter.count();
    }

    private double counter(String name) {
        Counter counter = meterRegistry.find(name).counter();
        return counter == null ? 0 : counter.count();
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }
}
