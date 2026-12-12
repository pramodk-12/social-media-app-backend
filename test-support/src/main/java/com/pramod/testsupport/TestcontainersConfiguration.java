package com.pramod.testsupport;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Real MongoDB and Kafka for integration tests, in Docker, the same versions as docker-compose.yml.
 * <p>
 * {@code @ServiceConnection} points Spring's Mongo and Kafka auto-configuration at the containers,
 * so tests need no connection properties. MongoDBContainer runs a one-node replica set, which is
 * what makes post-service's multi-document transactions testable for real.
 * <p>
 * Spring caches the application context across test classes that share a configuration, so the
 * containers start once per test JVM, not once per test.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    MongoDBContainer mongoDbContainer() {
        return new MongoDBContainer(DockerImageName.parse("mongo:8.0"));
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafkaContainer() {
        return new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"));
    }
}
