package com.pramod.feed.timeline;

import com.pramod.common.pagination.Cursor;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TimelineMergeTest {

    private static final String A = "000000000000000000000001", B = "000000000000000000000002",
            C = "000000000000000000000003", D = "000000000000000000000004";

    @Test
    void mergesSourcesNewestFirst_andKeepsTheNewestN() {
        List<TimelineEntry> home = List.of(e(A, 50), e(B, 30), e(C, 10));
        List<TimelineEntry> celebrity = List.of(e(D, 40), e("000000000000000000000005", 20));

        assertThat(TimelineMerge.newest(List.of(home, celebrity), 3))
                .containsExactly(e(A, 50), e(D, 40), e(B, 30));
    }

    @Test
    void aPostInTwoSources_isShownOnce() {
        // Fanned out just before its author became a celebrity: in the follower's timeline and the author's
        List<TimelineEntry> home = List.of(e(B, 30), e(A, 20));
        List<TimelineEntry> celebrity = List.of(e(B, 30));

        assertThat(TimelineMerge.newest(List.of(home, celebrity), 10)).containsExactly(e(B, 30), e(A, 20));
    }

    @Test
    void postsOfTheSameMillisecond_areOrderedByPostId_theSameWayEverywhere() {
        List<TimelineEntry> one = List.of(e(A, 10), e(C, 10));
        List<TimelineEntry> two = List.of(e(B, 10));

        assertThat(TimelineMerge.newest(List.of(one, two), 10)).containsExactly(e(C, 10), e(B, 10), e(A, 10));
    }

    @Test
    void theCursor_excludesItsOwnPost_andEverythingNewer_includingTiesWithAHigherId() {
        Cursor afterB = e(B, 10).toCursor();

        assertThat(e(A, 10).isOlderThan(afterB)).isTrue();
        assertThat(e(B, 10).isOlderThan(afterB)).isFalse();
        assertThat(e(C, 10).isOlderThan(afterB)).isFalse();
        assertThat(e(D, 9).isOlderThan(afterB)).isTrue();
        assertThat(e(A, 11).isOlderThan(afterB)).isFalse();
    }

    @Test
    void entriesSurviveTheRoundTripThroughACursorToken() {
        TimelineEntry entry = e(D, Instant.parse("2026-12-14T10:15:30.123Z").toEpochMilli());

        Cursor decoded = Cursor.decode(entry.toCursor().encode());

        assertThat(new TimelineEntry(decoded.id(), decoded.createdAt().toEpochMilli())).isEqualTo(entry);
    }

    private static TimelineEntry e(String postId, long millis) {
        return new TimelineEntry(postId, millis);
    }
}
