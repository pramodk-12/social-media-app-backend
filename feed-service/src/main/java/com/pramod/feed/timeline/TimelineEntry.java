package com.pramod.feed.timeline;

import com.pramod.common.pagination.Cursor;

import java.time.Instant;
import java.util.Comparator;

/**
 * One post in a timeline: its id and when it was posted, in milliseconds (MongoDB's and the
 * Redis score's resolution). Newest first, ties broken by post id, everywhere: Redis, MongoDB, the
 * merge and the page cursor all agree on one order, so a cursor means the same position in all.
 */
public record TimelineEntry(String postId, long createdAtMillis) {

    public static final Comparator<TimelineEntry> NEWEST_FIRST = Comparator
            .comparingLong(TimelineEntry::createdAtMillis).reversed()
            .thenComparing(TimelineEntry::postId, Comparator.reverseOrder());

    public static TimelineEntry of(String postId, Instant createdAt) {
        return new TimelineEntry(postId, createdAt.toEpochMilli());
    }

    /** Strictly after the cursor in newest-first order, i.e. not yet shown. */
    public boolean isOlderThan(Cursor cursor) {
        long cursorMillis = cursor.createdAt().toEpochMilli();
        return createdAtMillis < cursorMillis
                || (createdAtMillis == cursorMillis && postId.compareTo(cursor.id()) < 0);
    }

    public Cursor toCursor() {
        return new Cursor(Instant.ofEpochMilli(createdAtMillis), postId);
    }
}
