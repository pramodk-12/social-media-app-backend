package com.pramod.testsupport;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A real Redis for integration tests, the same version as docker-compose.yml. Separate from
 * {@link TestcontainersConfiguration} so services that don't use Redis don't start one.
 * <p>
 * Started like docker-compose.yml starts it: no snapshots, because the services treat Redis as a
 * cache that is either current or empty (see the compose file for why a stale copy is worse).
 */
@TestConfiguration(proxyBeanMethods = false)
public class RedisTestcontainersConfiguration {

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redisContainer() {
        return new GenericContainer<>(DockerImageName.parse("redis:8.2-alpine"))
                .withCommand("redis-server", "--save", "", "--appendonly", "no")
                .withExposedPorts(6379);
    }
}
