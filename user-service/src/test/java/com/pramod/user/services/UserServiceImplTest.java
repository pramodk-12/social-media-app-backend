package com.pramod.user.services;

import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.user.dto.UpdateProfileRequest;
import com.pramod.user.dto.UserDto;
import com.pramod.user.entities.UserEntity;
import com.pramod.user.repositories.UserRepository;
import com.pramod.user.services.Impl.UserServiceImpl;
import com.mongodb.client.result.UpdateResult;
import org.bson.BsonString;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("User Service Implementation - Unit Tests")
class UserServiceImplTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private MongoOperations mongo;

    private UserServiceImpl userService;
    private UserEntity userEntity;

    @BeforeEach
    void setUp() {
        userService = new UserServiceImpl(userRepository, mongo);
        userEntity = UserEntity.builder()
                .id("123")
                .username("vijay_dev")
                .email("vijay@example.com")
                .name("Vijay")
                .bio("Java Developer")
                .accountStatus("ACTIVE")
                .build();
    }

    @Test
    void createUser_upsertsByTheAuthServiceId_writingFieldsOnlyOnInsert() {
        UserDto dto = UserDto.builder().id("123").username("vijay_dev").email("vijay@example.com").build();
        when(mongo.upsert(any(Query.class), any(Update.class), eq(UserEntity.class)))
                .thenReturn(UpdateResult.acknowledged(0, 0L, new BsonString("123")));

        assertTrue(userService.createUser(dto));

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).upsert(query.capture(), update.capture(), eq(UserEntity.class));
        assertEquals(new Document("id", "123"), query.getValue().getQueryObject());
        // Everything under $setOnInsert and nothing under $set: an existing profile is left alone
        Document setOnInsert = (Document) update.getValue().getUpdateObject().get("$setOnInsert");
        assertEquals("vijay_dev", setOnInsert.get("username"));
        assertEquals("vijay@example.com", setOnInsert.get("email"));
        assertEquals(1, update.getValue().getUpdateObject().size());
        verify(userRepository, never()).save(any());
    }

    @Test
    void createUser_forAnExistingProfile_reportsADuplicate() {
        UserDto dto = UserDto.builder().id("123").username("vijay_dev").email("vijay@example.com").build();
        when(mongo.upsert(any(Query.class), any(Update.class), eq(UserEntity.class)))
                .thenReturn(UpdateResult.acknowledged(1, 0L, null));

        assertFalse(userService.createUser(dto));
    }

    @Test
    void getUserById_Success() {
        when(userRepository.findById("123")).thenReturn(Optional.of(userEntity));

        assertEquals("vijay_dev", userService.getUserById("123").getUsername());
    }

    @Test
    void getUserById_NotFound_ThrowsNotFound() {
        when(userRepository.findById("999")).thenReturn(Optional.empty());

        ResourceNotFoundException exception =
                assertThrows(ResourceNotFoundException.class, () -> userService.getUserById("999"));
        assertEquals("User not found: 999", exception.getMessage());
    }

    @Test
    void updateProfile_setsOnlyTheFieldsSent_inOneAtomicUpdate() {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(UserEntity.class)))
                .thenReturn(userEntity);

        userService.updateProfile("123", new UpdateProfileRequest(null, "Distributed systems"));

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class), eq(UserEntity.class));
        // Only bio is touched: name, username and email are never written back
        assertEquals(new Document("$set", new Document("bio", "Distributed systems")), update.getValue().getUpdateObject());
        verify(userRepository, never()).save(any());
    }

    @Test
    void updateProfile_unknownUser_ThrowsNotFound() {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(UserEntity.class)))
                .thenReturn(null);

        assertThrows(ResourceNotFoundException.class,
                () -> userService.updateProfile("999", new UpdateProfileRequest("Name", null)));
    }

    @Test
    void updateProfile_withNothingToChange_writesNothing() {
        when(userRepository.findById("123")).thenReturn(Optional.of(userEntity));

        assertEquals(userEntity, userService.updateProfile("123", new UpdateProfileRequest(null, null)));

        verifyNoInteractions(mongo);
    }
}
