package com.pramod.feed.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * feed.post-stats.*: the call to post-service for a feed page's counts.
 *
 * @param url            post-service's base URL (POST_SERVICE_URL in containers)
 * @param connectTimeout how long opening a connection may take; a refused connection fails at once
 * @param readTimeout    how long to wait for the answer once connected
 */
@ConfigurationProperties("feed.post-stats")
public record PostStatsProperties(
        @DefaultValue("http://localhost:8083") String url,
        @DefaultValue("250ms") Duration connectTimeout,
        @DefaultValue("500ms") Duration readTimeout) {
}
