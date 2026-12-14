package com.pramod.common.mongo;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * @param serverSelection how long an operation waits for a usable server (a primary, for writes);
 *                        covers a failover in progress or MongoDB being down
 * @param connect         how long opening one connection may take
 * @param read            how long to wait for a reply on an open connection. Far above any query
 *                        this system runs, and above a change stream's 1-second server-side wait,
 *                        so it only ever cuts off a connection that has gone silent
 */
@ConfigurationProperties("mongo.timeouts")
public record MongoTimeoutsProperties(
        @DefaultValue("5s") Duration serverSelection,
        @DefaultValue("2s") Duration connect,
        @DefaultValue("10s") Duration read) {
}
