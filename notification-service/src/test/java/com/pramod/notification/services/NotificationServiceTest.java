package com.pramod.notification.services;

import com.mongodb.client.result.UpdateResult;
import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.notification.entities.NotificationEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    @Mock
    private MongoOperations mongo;

    @InjectMocks
    private NotificationService notificationService;

    @Test
    void markAsRead_filtersByOwnerAndSetsReadAtomically() {
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(NotificationEntity.class)))
                .thenReturn(UpdateResult.acknowledged(1, 1L, null));

        notificationService.markAsRead("n-1", "owner");

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(query.capture(), update.capture(), eq(NotificationEntity.class));
        assertThat(query.getValue().getQueryObject().toString())
                .contains("id=n-1").contains("userId=owner");
        assertThat(update.getValue().getUpdateObject().toString()).contains("$set=Document{{isRead=true}}");
    }

    @Test
    void markAsRead_alreadyRead_isANoOpNotAnError() {
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(NotificationEntity.class)))
                .thenReturn(UpdateResult.acknowledged(1, 0L, null));

        assertDoesNotThrow(() -> notificationService.markAsRead("n-1", "owner"));
    }

    @Test
    void markAsRead_someoneElsesNotification_looksLikeItDoesNotExist() {
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(NotificationEntity.class)))
                .thenReturn(UpdateResult.acknowledged(0, 0L, null));

        assertThrows(ResourceNotFoundException.class, () -> notificationService.markAsRead("n-1", "attacker"));
    }
}
