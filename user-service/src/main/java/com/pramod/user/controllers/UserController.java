package com.pramod.user.controllers;

import com.pramod.user.dto.UpdateProfileRequest;
import com.pramod.user.dto.UserProfileResponse;
import com.pramod.user.services.UserService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * Writes only go through /me, where the user id comes from the authenticated identity,
 * never from the URL. That makes it impossible to edit someone else's profile.
 */
@RestController
@RequestMapping("/api/users")
public class UserController {
    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping("/me")
    public UserProfileResponse getMe(@AuthenticationPrincipal String userId) {
        return UserProfileResponse.ownerView(userService.getUserById(userId));
    }

    @PatchMapping("/me")
    public UserProfileResponse updateMe(@AuthenticationPrincipal String userId,
                                        @Valid @RequestBody UpdateProfileRequest request) {
        return UserProfileResponse.ownerView(userService.updateProfile(userId, request));
    }

    @GetMapping("/{id}")
    public UserProfileResponse getById(@PathVariable("id") String id) {
        return UserProfileResponse.publicView(userService.getUserById(id));
    }

    @GetMapping("/username/{username}")
    public UserProfileResponse getByUsername(@PathVariable("username") String username) {
        return UserProfileResponse.publicView(userService.getUserByUsername(username));
    }
}
