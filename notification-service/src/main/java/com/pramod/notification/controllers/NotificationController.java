package com.pramod.notification.controllers;

import com.pramod.common.pagination.CursorPage;
import com.pramod.notification.dto.NotificationResponse;
import com.pramod.notification.services.NotificationService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;

    @GetMapping
    public CursorPage<NotificationResponse> getNotifications(
            @AuthenticationPrincipal String userId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "" + CursorPage.DEFAULT_LIMIT) @Min(1) @Max(CursorPage.MAX_LIMIT) int limit) {
        return notificationService.getNotifications(userId, cursor, limit);
    }

    @PutMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markAsRead(@PathVariable String id, @AuthenticationPrincipal String userId) {
        notificationService.markAsRead(id, userId);
    }
}
