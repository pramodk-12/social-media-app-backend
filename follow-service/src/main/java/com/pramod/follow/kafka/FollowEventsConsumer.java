package com.pramod.follow.kafka;

import com.pramod.common.consumer.ConsumedEvents;
import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.events.Topics;
import com.pramod.follow.services.FollowCounters;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Service;

/** follow-service reads its own follow.events to keep follower and following counts. */
@Service
@RequiredArgsConstructor
@KafkaListener(topics = Topics.FOLLOW_EVENTS, groupId = "follow-service-group")
public class FollowEventsConsumer {

    private final FollowCounters counters;
    private final ConsumedEvents consumedEvents;

    @KafkaHandler
    public void followCreated(FollowCreatedEvent event,
                              @Header(name = EventHeaders.ID, required = false) String eventId) {
        if (!counters.apply(event.getFollowerId(), event.getFollowingId(), 1, eventId)) {
            consumedEvents.duplicate(event);
        }
    }

    @KafkaHandler
    public void followDeleted(FollowDeletedEvent event,
                              @Header(name = EventHeaders.ID, required = false) String eventId) {
        if (!counters.apply(event.getFollowerId(), event.getFollowingId(), -1, eventId)) {
            consumedEvents.duplicate(event);
        }
    }

    @KafkaHandler(isDefault = true)
    public void ignore(Object event) {
        // follow.events carries only these two today
    }
}
