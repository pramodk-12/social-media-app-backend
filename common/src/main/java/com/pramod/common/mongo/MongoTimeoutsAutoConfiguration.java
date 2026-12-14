package com.pramod.common.mongo;

import com.mongodb.MongoClientSettings;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.mongo.MongoClientSettingsBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.util.concurrent.TimeUnit;

/**
 * Bounds every wait on MongoDB in every service.
 * <p>
 * The driver's defaults suit a batch job, not a request: it waits up to 30 seconds to find a
 * primary, and forever for a reply. During a failover each request then holds a web thread for half
 * a minute; at a few hundred requests a second every thread is taken within a second, and the
 * service stops answering even the requests that never needed the database. A request that fails
 * after 5 seconds frees its thread, and the caller's own timeout and circuit breaker take over.
 * <p>
 * A replica-set election normally finishes in a few seconds, so 5 seconds rides out most of one.
 * Registered in META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports.
 */
@AutoConfiguration(beforeName = "org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration")
@ConditionalOnClass({MongoClientSettings.class, MongoClientSettingsBuilderCustomizer.class})
@EnableConfigurationProperties(MongoTimeoutsProperties.class)
public class MongoTimeoutsAutoConfiguration {

    @Bean
    MongoClientSettingsBuilderCustomizer mongoTimeouts(MongoTimeoutsProperties timeouts) {
        return settings -> settings
                .applyToClusterSettings(cluster -> cluster
                        .serverSelectionTimeout(timeouts.serverSelection().toMillis(), TimeUnit.MILLISECONDS))
                .applyToSocketSettings(socket -> socket
                        .connectTimeout((int) timeouts.connect().toMillis(), TimeUnit.MILLISECONDS)
                        .readTimeout((int) timeouts.read().toMillis(), TimeUnit.MILLISECONDS));
    }
}
