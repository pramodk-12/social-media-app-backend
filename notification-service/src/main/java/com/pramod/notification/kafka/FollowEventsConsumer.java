package com.pramod.notification.kafka;

import com.pramod.common.consumer.ConsumedEvents;
import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.time.Timestamps;
import com.pramod.notification.entities.NotificationEntity;
import com.pramod.notification.repositories.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Service;

/** follow.events: a new follow notifies the followed user; unfollows notify no one. */
@Service
@RequiredArgsConstructor
@KafkaListener(topics = Topics.FOLLOW_EVENTS, groupId = "notification-service-group")
public class FollowEventsConsumer {

    private final NotificationRepository notificationRepository;
    private final ConsumedEvents consumedEvents;

    /**
     * Insert, never save: the unique index on the event id rejects a redelivered event's second
     * notification, which is how a duplicate is recognised. The event id is bound as a String,
     * which Spring Kafka decodes from the header's bytes; declared as Object, the parameter
     * receives the payload instead.
     */
    @KafkaHandler
    public void followCreated(FollowCreatedEvent event,
                              @Header(name = EventHeaders.ID, required = false) String eventId) {
        NotificationEntity notification = new NotificationEntity();
        notification.setUserId(event.getFollowingId());
        notification.setType("FOLLOW");
        notification.setActorId(event.getFollowerId());
        notification.setMessage("started following you");
        notification.setRead(false);
        notification.setCreatedAt(Timestamps.now());
        notification.setEventId(eventId);

        try {
            notificationRepository.insert(notification);
        } catch (DuplicateKeyException alreadyNotified) {
            consumedEvents.duplicate(event);
        }
    }

    @KafkaHandler(isDefault = true)
    public void ignore(Object event) {
        // Not for this service
    }
}
