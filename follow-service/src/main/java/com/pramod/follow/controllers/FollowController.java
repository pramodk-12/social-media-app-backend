package com.pramod.follow.controllers;

import com.pramod.common.pagination.CursorPage;
import com.pramod.follow.dto.FollowCountsResponse;
import com.pramod.follow.dto.FollowResponse;
import com.pramod.follow.services.FollowService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Follow and unfollow are idempotent: repeating either leaves the same state, so both return 204. */
@RestController
@RequestMapping("/api/follow")
@RequiredArgsConstructor
public class FollowController {

    private final FollowService followService;

    @PostMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void follow(@AuthenticationPrincipal String followerId, @PathVariable String userId) {
        followService.follow(followerId, userId);
    }

    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unfollow(@AuthenticationPrincipal String followerId, @PathVariable String userId) {
        followService.unfollow(followerId, userId);
    }

    @GetMapping("/counts/{userId}")
    public FollowCountsResponse getCounts(@PathVariable String userId) {
        return followService.getCounts(userId);
    }

    @GetMapping("/followers/{userId}")
    public CursorPage<FollowResponse> getFollowers(
            @PathVariable String userId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "" + CursorPage.DEFAULT_LIMIT) @Min(1) @Max(CursorPage.MAX_LIMIT) int limit) {
        return followService.getFollowers(userId, cursor, limit);
    }

    @GetMapping("/following/{userId}")
    public CursorPage<FollowResponse> getFollowing(
            @PathVariable String userId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "" + CursorPage.DEFAULT_LIMIT) @Min(1) @Max(CursorPage.MAX_LIMIT) int limit) {
        return followService.getFollowing(userId, cursor, limit);
    }
}
