package com.pramod.common.consumer;

import com.pramod.common.events.Topics;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;

import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** What this service's listeners read, taken from the listeners themselves so it cannot drift. */
public class ConsumedTopics {

    private final KafkaListenerEndpointRegistry registry;

    public ConsumedTopics(KafkaListenerEndpointRegistry registry) {
        this.registry = registry;
    }

    /** Every topic a listener of this service subscribes to. */
    public Set<String> topics() {
        return registry.getAllListenerContainers().stream()
                .map(container -> container.getContainerProperties().getTopics())
                .filter(Objects::nonNull)
                .flatMap(Arrays::stream)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /** The consumed event topics, i.e. those with a declared dead-letter topic. */
    public Set<String> replayable() {
        return topics().stream().filter(Topics.ALL::contains).collect(Collectors.toCollection(TreeSet::new));
    }

    /** The consumer groups of this service: a dead letter records which group failed on it. */
    public Set<String> groupIds() {
        return registry.getAllListenerContainers().stream()
                .map(MessageListenerContainer::getGroupId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
