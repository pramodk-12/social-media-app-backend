package com.pramod.user.kafka;

import com.pramod.common.events.UserCreatedEvent;
import com.pramod.user.dto.UserDto;
import com.pramod.user.services.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
public class KafkaConsumer {

    @Autowired
    private UserService userService;

    @KafkaListener(topics = "user.created", groupId = "user-service-group")
    public void handleUserCreated(UserCreatedEvent event) {
        UserDto dto = new UserDto();
        // Reuse the auth id so the userId in the JWT resolves to this profile
        dto.setId(event.getUserId());
        dto.setUsername(event.getUsername());
        dto.setEmail(event.getEmail());
        dto.setAccountCreatedAt(Instant.parse(event.getCreatedAt())); // events carry ISO-8601 strings
        userService.createUser(dto);
    }
}
