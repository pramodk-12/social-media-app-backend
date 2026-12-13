package com.pramod.feed.kafka;

import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.Topics;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Records this service parked after its retries ran out, from both topics it consumes. The envelope
 * says what each one was without parsing the body. Replaying them comes in Phase 6.
 */
@Slf4j
@Component
public class DeadLetterConsumer {

    @KafkaListener(topics = {Topics.POST_EVENTS + Topics.DEAD_LETTER_SUFFIX,
            Topics.FOLLOW_EVENTS + Topics.DEAD_LETTER_SUFFIX}, groupId = "dlq-group")
    public void deadLetter(ConsumerRecord<String, Object> record) {
        log.error("Dead letter on {}: {} {} (key {})", record.topic(),
                EventHeaders.value(record.headers(), EventHeaders.TYPE),
                EventHeaders.value(record.headers(), EventHeaders.ID), record.key());
    }
}
