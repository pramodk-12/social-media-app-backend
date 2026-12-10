package com.pramod.post.storage;

import com.pramod.common.exception.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ImageStorageServiceTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I', 'H', 'D', 'R'};

    @TempDir
    Path tempDir;

    private Path uploadDir;
    private ImageStorageService storage;

    @BeforeEach
    void setUp() {
        uploadDir = tempDir.resolve("uploads");
        storage = new ImageStorageService(uploadDir.toString(), "http://gateway:8080/");
    }

    @Test
    void publicUrl_comesFromConfiguration() {
        assertEquals("http://gateway:8080/images/abc.png", storage.publicUrl("abc.png"));
    }

    @Test
    void store_ignoresClientFilename_andUsesDetectedType() throws IOException {
        // A traversal attempt in the filename must have no effect on where the file lands
        MockMultipartFile file = new MockMultipartFile("image", "../../evil.html", "text/html", PNG);

        String key = storage.store(file);

        assertTrue(key.matches("[0-9a-f-]{36}\\.png"), key);
        assertArrayEquals(PNG, Files.readAllBytes(uploadDir.resolve(key)));
        assertFalse(Files.exists(tempDir.resolve("evil.html")));
    }

    @Test
    void store_rejectsHtmlDisguisedAsImage() {
        byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("image", "cat.png", "image/png", html);

        assertThrows(BadRequestException.class, () -> storage.store(file));
        assertFalse(Files.exists(uploadDir) && uploadDir.toFile().list().length > 0);
    }

    @Test
    void store_rejectsEmptyFile() {
        MockMultipartFile file = new MockMultipartFile("image", "empty.png", "image/png", new byte[0]);

        assertThrows(BadRequestException.class, () -> storage.store(file));
    }

    @Test
    void deleteQuietly_removesStoredFile() {
        String key = storage.store(new MockMultipartFile("image", "a.png", "image/png", PNG));

        storage.deleteQuietly(key);

        assertFalse(Files.exists(uploadDir.resolve(key)));
    }

    @Test
    void deleteQuietly_neverTouchesFilesOutsideUploadDir() throws IOException {
        Path outside = Files.writeString(tempDir.resolve("secret.txt"), "keep me");

        storage.deleteQuietly("../secret.txt");

        assertTrue(Files.exists(outside));
    }
}
