package com.pramod.notification.kafka;

import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.time.Timestamps;
import com.pramod.notification.entities.NotificationEntity;
import com.pramod.notification.repositories.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

/** follow.events: a new follow notifies the followed user; unfollows notify no one. */
@Service
@RequiredArgsConstructor
@KafkaListener(topics = Topics.FOLLOW_EVENTS, groupId = "notification-service-group")
public class FollowEventsConsumer {

    private final NotificationRepository notificationRepository;

    @KafkaHandler
    public void followCreated(FollowCreatedEvent event) {
        NotificationEntity notification = new NotificationEntity();
        notification.setUserId(event.getFollowingId());
        notification.setType("FOLLOW");
        notification.setActorId(event.getFollowerId());
        notification.setMessage("started following you");
        notification.setRead(false);
        notification.setCreatedAt(Timestamps.now());

        notificationRepository.save(notification);
    }

    @KafkaHandler(isDefault = true)
    public void ignore(Object event) {
        // Not for this service
    }
}
