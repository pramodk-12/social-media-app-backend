package com.pramod.user.kafka;

import com.pramod.common.consumer.ConsumedEvents;
import com.pramod.common.events.Topics;
import com.pramod.common.events.UserCreatedEvent;
import com.pramod.user.dto.UserDto;
import com.pramod.user.services.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * One listener per topic; each record goes to the handler for its payload class (the JSON type
 * header). Event types this service has no use for fall through to the default handler.
 */
@Service
@RequiredArgsConstructor
@KafkaListener(topics = Topics.USER_EVENTS, groupId = "user-service-group")
public class KafkaConsumer {

    private final UserService userService;
    private final ConsumedEvents consumedEvents;

    @KafkaHandler
    public void handleUserCreated(UserCreatedEvent event) {
        UserDto dto = new UserDto();
        // Reuse the auth id so the userId in the JWT resolves to this profile
        dto.setId(event.getUserId());
        dto.setUsername(event.getUsername());
        dto.setEmail(event.getEmail());
        dto.setAccountCreatedAt(Instant.parse(event.getCreatedAt())); // events carry ISO-8601 strings
        if (!userService.createUser(dto)) {
            consumedEvents.duplicate(event);
        }
    }

    @KafkaHandler(isDefault = true)
    public void ignore(Object event) {
        // Not for this service
    }
}
