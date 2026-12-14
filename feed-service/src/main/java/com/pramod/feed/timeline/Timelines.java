package com.pramod.feed.timeline;

import com.pramod.feed.cache.RedisBreaker;
import com.pramod.common.pagination.Cursor;
import com.pramod.feed.config.FeedProperties;
import com.pramod.feed.entities.FeedEntity;
import com.pramod.feed.entities.FeedPost;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Reads timelines, from Redis where it can and from MongoDB where it must, counting which:
 * feed_timeline_reads_total{source=...}
 * <ul>
 *   <li>cache: the page came from Redis;</li>
 *   <li>rebuild: Redis had no complete copy, so MongoDB's newest entries were read and cached;</li>
 *   <li>database: the page reaches past what Redis keeps, into MongoDB;</li>
 *   <li>cache_down: Redis failed, MongoDB answered alone.</li>
 * </ul>
 */
@Slf4j
@Component
public class Timelines {

    private final TimelineCache cache;
    private final MongoOperations mongo;
    private final FeedProperties properties;
    private final MeterRegistry meterRegistry;
    private final RedisBreaker redisBreaker;

    public Timelines(TimelineCache cache, MongoOperations mongo, FeedProperties properties, MeterRegistry meterRegistry,
                     RedisBreaker redisBreaker) {
        this.redisBreaker = redisBreaker;
        this.cache = cache;
        this.mongo = mongo;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
    }

    /** A user's own timeline (what was fanned out to them) or a celebrity's (what they posted). */
    public record Source(String key, boolean home, String ownerId) {

        public static Source forUser(String userId) {
            return new Source(TimelineCache.home(userId), true, userId);
        }

        public static Source forAuthor(String authorId) {
            return new Source(TimelineCache.author(authorId), false, authorId);
        }
    }

    /** Up to n entries after the cursor from each source, newest first. */
    public List<List<TimelineEntry>> read(List<Source> sources, Cursor after, int n) {
        Map<String, TimelineCache.Slice> slices;
        try {
            slices = redisBreaker.call(() -> cache.read(sources.stream().map(Source::key).toList(), after, n));
        } catch (DataAccessException e) {
            RedisBreaker.logFailure(log, "Timeline cache unavailable, reading MongoDB", e);
            count("cache_down", sources.size());
            return sources.stream().map(source -> fromDatabase(source, after, n)).toList();
        }

        List<List<TimelineEntry>> pages = new ArrayList<>();
        for (Source source : sources) {
            pages.add(page(source, slices.get(source.key()), after, n));
        }
        return pages;
    }

    private List<TimelineEntry> page(Source source, TimelineCache.Slice slice, Cursor after, int n) {
        if (!slice.complete()) {
            slice = rebuild(source, after, n);
        } else {
            count("cache", 1);
        }
        List<TimelineEntry> entries = new ArrayList<>(slice.entries());
        if (entries.size() < n && slice.truncated()) {
            // Past the newest timeline-size entries: the rest is in MongoDB only
            Cursor from = entries.isEmpty() ? after : entries.get(entries.size() - 1).toCursor();
            entries.addAll(fromDatabase(source, from, n - entries.size()));
            count("database", 1);
        }
        return entries;
    }

    private TimelineCache.Slice rebuild(Source source, Cursor after, int n) {
        List<TimelineEntry> newest = fromDatabase(source, null, properties.timelineSize());
        try {
            redisBreaker.run(() -> cache.rebuild(source.key(), newest));
        } catch (DataAccessException e) {
            RedisBreaker.logFailure(log, "Could not cache timeline " + source.key(), e);
        }
        count("rebuild", 1);
        List<TimelineEntry> page = newest.stream().filter(e -> after == null || e.isOlderThan(after)).limit(n).toList();
        return new TimelineCache.Slice(true, newest.size() >= properties.timelineSize(), page);
    }

    /**
     * Keyset page from MongoDB, in the same order as Redis: newest first, ties by post id. The
     * redundant {@code createdAt <= cursor} bound lets the planner start the index scan at the
     * cursor (see KeysetPagination).
     */
    List<TimelineEntry> fromDatabase(Source source, Cursor after, int n) {
        String postIdField = source.home() ? "postId" : "id";
        Criteria criteria = where(source.home() ? "userId" : "authorId").is(source.ownerId());
        if (after != null) {
            criteria = new Criteria().andOperator(criteria,
                    where("createdAt").lte(after.createdAt()),
                    new Criteria().orOperator(
                            where("createdAt").lt(after.createdAt()),
                            where("createdAt").is(after.createdAt()).and(postIdField).lt(after.id())));
        }
        Query query = new Query(criteria).with(Sort.by(Sort.Direction.DESC, "createdAt", postIdField)).limit(n);
        query.fields().include("createdAt", postIdField);

        Map<String, TimelineEntry> rows = new LinkedHashMap<>();
        if (source.home()) {
            mongo.find(query, FeedEntity.class).forEach(r -> rows.put(r.getPostId(), TimelineEntry.of(r.getPostId(), r.getCreatedAt())));
        } else {
            mongo.find(query, FeedPost.class).forEach(r -> rows.put(r.getId(), TimelineEntry.of(r.getId(), r.getCreatedAt())));
        }
        return List.copyOf(rows.values());
    }

    private void count(String source, int timelines) {
        Counter.builder("feed.timeline.reads")
                .description("Timelines read for feed pages, by where the page came from")
                .tag("source", source)
                .register(meterRegistry)
                .increment(timelines);
    }
}
