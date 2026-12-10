package com.pramod.notification.services;

import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.notification.entities.NotificationEntity;
import com.pramod.notification.repositories.NotificationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    @Mock
    private NotificationRepository repository;

    @InjectMocks
    private NotificationService notificationService;

    @Test
    void markAsRead_ownNotification_marksItRead() {
        NotificationEntity notification = new NotificationEntity();
        notification.setId("n-1");
        notification.setUserId("owner");
        when(repository.findByIdAndUserId("n-1", "owner")).thenReturn(Optional.of(notification));

        notificationService.markAsRead("n-1", "owner");

        assertTrue(notification.isRead());
        verify(repository).save(notification);
    }

    @Test
    void markAsRead_someoneElsesNotification_looksLikeItDoesNotExist() {
        when(repository.findByIdAndUserId("n-1", "attacker")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> notificationService.markAsRead("n-1", "attacker"));

        verify(repository, never()).save(any());
    }
}
