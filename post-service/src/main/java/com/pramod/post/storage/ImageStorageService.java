package com.pramod.post.storage;

import com.pramod.common.exception.BadRequestException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;

/**
 * Stores post images on local disk, served back under /images/.
 * <p>
 * Nothing the client sends decides where or how a file is stored:
 * <ul>
 *   <li>the name is a random UUID, so no path traversal and no overwriting another user's file;</li>
 *   <li>the type comes from the file's leading bytes, not its filename or Content-Type,
 *       so an HTML or script file can't be uploaded as an "image" and served from our domain.</li>
 * </ul>
 * Local disk only works for a single instance; moving to object storage comes later.
 */
@Slf4j
@Service
public class ImageStorageService {

    private final Path root;
    private final String publicBaseUrl;

    public ImageStorageService(@Value("${post.upload.dir}") String uploadDir,
                               @Value("${post.images.public-base-url}") String publicBaseUrl) {
        this.root = Paths.get(uploadDir).toAbsolutePath().normalize();
        this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
    }

    /** Saves the image and returns its storage key. */
    public String store(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("Image file is required");
        }

        try (InputStream in = new BufferedInputStream(file.getInputStream())) {
            in.mark(ImageType.HEADER_LENGTH);
            byte[] header = in.readNBytes(ImageType.HEADER_LENGTH);
            in.reset();

            ImageType type = ImageType.detect(header).orElseThrow(() ->
                    new BadRequestException("Unsupported image type: only JPEG, PNG, GIF and WebP are accepted"));

            String key = UUID.randomUUID() + "." + type.extension();
            Path target = resolve(key);
            Files.createDirectories(root);
            try {
                Files.copy(in, target); // never REPLACE_EXISTING: a fresh UUID can't collide
            } catch (IOException e) {
                Files.deleteIfExists(target); // don't leave a half-written file behind
                throw e;
            }
            return key;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to store image", e);
        }
    }

    /**
     * URL clients load the image from. Built from configuration, never from the request:
     * Host and X-Forwarded-Host are client-controlled, and a URL derived from them would
     * be stored and shown to every viewer (host header injection).
     */
    public String publicUrl(String key) {
        return publicBaseUrl + "/images/" + key;
    }

    /** Best effort: a leftover file wastes disk but breaks nothing, so failures are only logged. */
    public void deleteQuietly(String key) {
        if (key == null) {
            return;
        }
        try {
            Files.deleteIfExists(resolve(key));
        } catch (IOException | RuntimeException e) {
            log.warn("Could not delete image {}", key, e);
        }
    }

    // Keys are generated here, but still never let one resolve outside the upload directory
    private Path resolve(String key) {
        Path path = root.resolve(key).normalize();
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("Invalid image key: " + key);
        }
        return path;
    }
}
