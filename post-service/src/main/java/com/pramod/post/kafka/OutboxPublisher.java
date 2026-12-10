package com.pramod.post.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pramod.post.entities.OutboxEvent;
import com.pramod.post.repositories.OutboxRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxPublisher {

    private static final long SEND_TIMEOUT_SECONDS = 10;

    private final OutboxRepository outboxRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @Scheduled(fixedRate = 5000)
    public void publishEvents() {

        List<OutboxEvent> events = outboxRepository.findTop100ByStatusOrderByCreatedAtAsc(OutboxEvent.STATUS_NEW);

        for (OutboxEvent event : events) {
            try {
                // Send the typed event so JsonSerializer adds the type header consumers rely on
                Object payload = objectMapper.readValue(event.getPayload(), Class.forName(event.getPayloadType()));

                // Wait for the broker ack before marking SENT; on failure the event stays NEW and is retried
                kafkaTemplate.send(event.getEventType(), event.getAggregateId(), payload)
                        .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);

                event.setStatus(OutboxEvent.STATUS_SENT);
                outboxRepository.save(event);

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.error("Failed to publish outbox event {}", event.getId(), e);
            }
        }
    }
}
