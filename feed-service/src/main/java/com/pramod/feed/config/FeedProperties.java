package com.pramod.feed.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * feed.*: when fan-out switches to fan-out on read, and how much of each timeline Redis keeps.
 *
 * @param celebrityThreshold followers from which an author's posts are no longer copied into each
 *                           follower's feed, but read from the author's own timeline
 * @param timelineSize       newest entries Redis keeps per timeline; older pages are read from MongoDB
 * @param timelineTtl        how long an unread timeline stays in Redis; every read restarts it
 * @param postTtl            how long a post's content stays cached
 * @param celebritiesTtl     how long a user's "celebrities I follow" stays cached. Changes to it are
 *                           detected at once; this only bounds the cost of a missed invalidation
 */
@ConfigurationProperties("feed")
public record FeedProperties(
        @DefaultValue("10000") int celebrityThreshold,
        @DefaultValue("500") int timelineSize,
        @DefaultValue("24h") Duration timelineTtl,
        @DefaultValue("24h") Duration postTtl,
        @DefaultValue("60s") Duration celebritiesTtl) {
}
