package com.pramod.post.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.web.multipart.MultipartFile;

/** Multipart form for creating a post; bound with @ModelAttribute, hence a mutable class. */
@Data
public class CreatePostRequest {

    @NotNull(message = "is required")
    private MultipartFile image;

    @Size(max = 2200)
    private String caption;
}
