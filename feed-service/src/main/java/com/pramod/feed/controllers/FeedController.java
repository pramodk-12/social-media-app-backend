package com.pramod.feed.controllers;

import com.pramod.feed.dto.FeedItemResponse;
import com.pramod.feed.repositories.FeedRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/feed")
public class FeedController {
    private final FeedRepository feedRepository;

    @GetMapping
    public List<FeedItemResponse> getFeed(@AuthenticationPrincipal String userId) {
        return feedRepository.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(FeedItemResponse::from)
                .toList();
    }
}
