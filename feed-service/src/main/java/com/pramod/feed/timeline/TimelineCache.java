package com.pramod.feed.timeline;

import com.pramod.common.pagination.Cursor;
import com.pramod.feed.config.FeedProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.connection.zset.Tuple;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Timelines in Redis: one sorted set per timeline, post id scored by posted-at millis, capped at the
 * newest feed.timeline-size entries. Reading a page is a range query on the score, O(log n + page).
 * <p>
 * <b>A cache, not the source of truth.</b> MongoDB holds every timeline in full; Redis holds the
 * newest part of the timelines people are reading. Any of it can be lost, evicted or expired and is
 * rebuilt on the next read. That is why Redis runs without snapshots (docker-compose.yml).
 * <p>
 * <b>The "complete" marker.</b> A set can exist without being complete: fan-out adds to every
 * follower's timeline, cached or not (see timeline_add.lua for why). Only a rebuild from MongoDB adds
 * the marker, so a set without one is rebuilt before it is trusted.
 */
@Component
public class TimelineCache {

    static final String COMPLETE = "~complete";
    // Above any posted-at millis, below the marker's +inf: "from the newest entry"
    private static final double NEWEST = 1e18;

    private final StringRedisTemplate redis;
    private final FeedProperties properties;
    private final byte[] addScript = script("scripts/timeline_add.lua");
    private final byte[] rebuildScript = script("scripts/timeline_rebuild.lua");

    public TimelineCache(StringRedisTemplate redis, FeedProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    public static String home(String userId) {
        return "feed:home:" + userId;
    }

    public static String author(String authorId) {
        return "feed:author:" + authorId;
    }

    /** Adds one post to many timelines (a fan-out batch) in one round trip. */
    public void addToAll(Collection<String> keys, TimelineEntry entry) {
        byte[][] args = {
                bytes(String.valueOf(entry.createdAtMillis())), bytes(entry.postId()),
                bytes(String.valueOf(properties.timelineSize())), bytes(String.valueOf(properties.timelineTtl().toMillis()))};
        redis.executePipelined((RedisCallback<Object>) connection -> {
            for (String key : keys) {
                connection.scriptingCommands().eval(addScript, ReturnType.INTEGER, 1, concat(bytes(key), args));
            }
            return null;
        });
    }

    /** Marks a timeline complete, adding MongoDB's newest entries (newest first, at most timeline-size). */
    public void rebuild(String key, List<TimelineEntry> newest) {
        List<byte[]> args = new ArrayList<>();
        args.add(bytes(String.valueOf(properties.timelineTtl().toMillis())));
        args.add(bytes(String.valueOf(properties.timelineSize())));
        for (TimelineEntry entry : newest) {
            args.add(bytes(String.valueOf(entry.createdAtMillis())));
            args.add(bytes(entry.postId()));
        }
        byte[][] keysAndArgs = new byte[args.size() + 1][];
        keysAndArgs[0] = bytes(key);
        for (int i = 0; i < args.size(); i++) {
            keysAndArgs[i + 1] = args.get(i);
        }
        redis.execute((RedisCallback<Object>) connection ->
                connection.scriptingCommands().eval(rebuildScript, ReturnType.INTEGER, 1, keysAndArgs));
    }

    public void remove(Collection<String> keys, Collection<String> postIds) {
        if (postIds.isEmpty()) {
            return;
        }
        String[] members = postIds.toArray(String[]::new);
        redis.executePipelined((RedisCallback<Object>) connection -> {
            for (String key : keys) {
                connection.zSetCommands().zRem(bytes(key), toBytes(members));
            }
            return null;
        });
    }

    /**
     * Up to n entries after the cursor from each timeline, all in one round trip. Reading a timeline
     * also restarts its expiry, so the timelines of people who read stay cached.
     */
    public Map<String, Slice> read(List<String> keys, Cursor after, int n) {
        double max = after == null ? NEWEST : after.createdAt().toEpochMilli();
        List<Object> replies = redis.executePipelined((RedisCallback<Object>) connection -> {
            for (String key : keys) {
                readOne(connection, bytes(key), max, after != null, n);
            }
            return null;
        });

        Map<String, Slice> slices = new LinkedHashMap<>();
        for (int i = 0; i < keys.size(); i++) {
            List<Object> reply = replies.subList(i * COMMANDS_PER_READ, (i + 1) * COMMANDS_PER_READ);
            slices.put(keys.get(i), slice(reply, after, n));
        }
        return slices;
    }

    private static final int COMMANDS_PER_READ = 5;

    private void readOne(RedisConnection connection, byte[] key, double max, boolean exclusive, int n) {
        connection.zSetCommands().zScore(key, bytes(COMPLETE));
        connection.zSetCommands().zCard(key);
        // Strictly older than the cursor's millisecond...
        Range.Bound<Double> upper = exclusive ? Range.Bound.exclusive(max) : Range.Bound.inclusive(max);
        connection.zSetCommands().zRevRangeByScoreWithScores(key,
                Range.of(Range.Bound.inclusive(0d), upper), Limit.limit().count(n));
        // ...plus the cursor's own millisecond, whose entries are filtered by post id below
        connection.zSetCommands().zRangeByScoreWithScores(key, Range.closed(max, max));
        connection.keyCommands().pExpire(key, properties.timelineTtl().toMillis());
    }

    private Slice slice(List<Object> reply, Cursor after, int n) {
        boolean complete = reply.get(0) != null;
        long size = reply.get(1) == null ? 0 : ((Number) reply.get(1)).longValue() - (complete ? 1 : 0);

        List<TimelineEntry> entries = new ArrayList<>(entries(reply.get(2)));
        if (after != null) {
            entries.addAll(entries(reply.get(3)).stream().filter(e -> e.isOlderThan(after)).toList());
        }
        entries.sort(TimelineEntry.NEWEST_FIRST);
        // Full means older entries may have been trimmed away: they are in MongoDB only
        boolean truncated = size >= properties.timelineSize();
        return new Slice(complete, truncated, entries.stream().limit(n).toList());
    }

    private static List<TimelineEntry> entries(Object reply) {
        if (!(reply instanceof Set<?> tuples)) {
            return List.of();
        }
        List<TimelineEntry> entries = new ArrayList<>();
        for (Object tuple : tuples) {
            String member;
            Double score;
            if (tuple instanceof ZSetOperations.TypedTuple<?> typed) {
                member = String.valueOf(typed.getValue());
                score = typed.getScore();
            } else {
                Tuple raw = (Tuple) tuple;
                member = new String(raw.getValue(), StandardCharsets.UTF_8);
                score = raw.getScore();
            }
            if (!COMPLETE.equals(member) && score != null) {
                entries.add(new TimelineEntry(member, score.longValue()));
            }
        }
        return entries;
    }

    /**
     * One timeline's part of a page.
     *
     * @param complete  rebuilt from MongoDB and trustworthy; if false, rebuild before using it
     * @param truncated older entries than these may exist in MongoDB only
     * @param entries   newest first, after the cursor, at most n
     */
    public record Slice(boolean complete, boolean truncated, List<TimelineEntry> entries) {
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[][] toBytes(String[] values) {
        byte[][] result = new byte[values.length][];
        for (int i = 0; i < values.length; i++) {
            result[i] = bytes(values[i]);
        }
        return result;
    }

    private static byte[][] concat(byte[] first, byte[][] rest) {
        byte[][] all = new byte[rest.length + 1][];
        all[0] = first;
        System.arraycopy(rest, 0, all, 1, rest.length);
        return all;
    }

    private static byte[] script(String path) {
        try {
            return StreamUtils.copyToByteArray(new ClassPathResource(path).getInputStream());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
