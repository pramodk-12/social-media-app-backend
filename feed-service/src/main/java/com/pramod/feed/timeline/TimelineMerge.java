package com.pramod.feed.timeline;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The read side of hybrid fan-out: a feed is the user's own timeline (posts fanned out to them)
 * merged with the timeline of every celebrity they follow.
 * <p>
 * Each source contributes its newest n entries after the cursor, so the newest n of the union are
 * among them. A post can be in two sources, when it was fanned out just before its author became a
 * celebrity; it is shown once.
 */
public final class TimelineMerge {

    private TimelineMerge() {
    }

    public static List<TimelineEntry> newest(Collection<List<TimelineEntry>> sources, int n) {
        Set<String> seen = new HashSet<>();
        return sources.stream()
                .flatMap(List::stream)
                .sorted(TimelineEntry.NEWEST_FIRST)
                .filter(entry -> seen.add(entry.postId()))
                .limit(n)
                .toList();
    }
}
