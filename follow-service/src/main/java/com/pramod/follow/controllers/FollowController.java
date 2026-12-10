package com.pramod.follow.controllers;

import com.pramod.follow.services.FollowService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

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

    @GetMapping("/followers/{userId}")
    public List<String> getFollowers(@PathVariable String userId) {
        return followService.getFollowers(userId);
    }

    @GetMapping("/following/{userId}")
    public List<String> getFollowing(@PathVariable String userId) {
        return followService.getFollowing(userId);
    }
}
