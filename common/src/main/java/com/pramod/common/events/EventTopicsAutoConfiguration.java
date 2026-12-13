package com.pramod.common.events;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

import java.util.stream.Stream;

/**
 * Declares every event topic, and its dead-letter topic, in every service that uses Kafka. Spring's
 * KafkaAdmin creates any that are missing at start-up, before listeners subscribe, so the partition
 * count is always {@link Topics#PARTITIONS}. Left to the broker, a topic would be auto-created with
 * one partition by whichever client touched it first.
 * <p>
 * A dead-letter topic gets the same partition count because a failed record is parked in the
 * partition with its original number. Replication is left to the broker's default: 1 on the single
 * local broker, 3 on a production cluster.
 */
@AutoConfiguration
@ConditionalOnClass(KafkaAdmin.class)
public class EventTopicsAutoConfiguration {

    @Bean
    KafkaAdmin.NewTopics eventTopics() {
        return new KafkaAdmin.NewTopics(Topics.ALL.stream()
                .flatMap(topic -> Stream.of(topic, Topics.deadLetter(topic)))
                .map(topic -> TopicBuilder.name(topic).partitions(Topics.PARTITIONS).build())
                .toArray(NewTopic[]::new));
    }
}
