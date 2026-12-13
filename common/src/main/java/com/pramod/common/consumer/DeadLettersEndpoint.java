package com.pramod.common.consumer;

import com.pramod.common.events.Topics;
import org.springframework.boot.actuate.endpoint.InvalidEndpointRequestException;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;

import java.util.Map;
import java.util.TreeMap;

/**
 * {@code GET /actuator/deadletters}: dead letters since this service's last replay, per topic.
 * {@code POST /actuator/deadletters/{topic}}: replay this service's dead letters for one topic.
 * <p>
 * On the management port, which the gateway does not route and compose does not publish: an
 * operator's tool, reachable from inside the network only.
 */
@Endpoint(id = "deadletters")
public class DeadLettersEndpoint {

    private final DeadLetterReplayer replayer;
    private final ConsumedTopics consumedTopics;

    public DeadLettersEndpoint(DeadLetterReplayer replayer, ConsumedTopics consumedTopics) {
        this.replayer = replayer;
        this.consumedTopics = consumedTopics;
    }

    @ReadOperation
    public Map<String, Long> sinceLastReplay() {
        Map<String, Long> waiting = new TreeMap<>();
        consumedTopics.replayable().forEach(topic -> waiting.put(Topics.deadLetter(topic), replayer.sinceLastReplay(topic)));
        return waiting;
    }

    @WriteOperation
    public DeadLetterReplayer.Result replay(@Selector String topic) {
        String source = topic.endsWith(Topics.DEAD_LETTER_SUFFIX)
                ? topic.substring(0, topic.length() - Topics.DEAD_LETTER_SUFFIX.length())
                : topic;
        if (!consumedTopics.replayable().contains(source)) {
            throw new InvalidEndpointRequestException("Not a topic this service consumes: " + topic,
                    "Expected one of " + consumedTopics.replayable());
        }
        return replayer.replay(source, consumedTopics.groupIds());
    }
}
