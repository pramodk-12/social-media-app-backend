package com.pramod.post.storage;

import java.util.Optional;

/** Accepted image formats, recognised by their leading bytes ("magic numbers"). */
enum ImageType {
    JPEG("jpg"),
    PNG("png"),
    GIF("gif"),
    WEBP("webp");

    /** Enough bytes to tell every supported format apart. */
    static final int HEADER_LENGTH = 12;

    private final String extension;

    ImageType(String extension) {
        this.extension = extension;
    }

    String extension() {
        return extension;
    }

    static Optional<ImageType> detect(byte[] header) {
        if (matches(header, 0, 0xFF, 0xD8, 0xFF)) {
            return Optional.of(JPEG);
        }
        if (matches(header, 0, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) {
            return Optional.of(PNG);
        }
        if (matches(header, 0, 'G', 'I', 'F', '8')) { // GIF87a or GIF89a
            return Optional.of(GIF);
        }
        if (matches(header, 0, 'R', 'I', 'F', 'F') && matches(header, 8, 'W', 'E', 'B', 'P')) {
            return Optional.of(WEBP);
        }
        return Optional.empty();
    }

    private static boolean matches(byte[] header, int offset, int... expected) {
        if (header.length < offset + expected.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if ((header[offset + i] & 0xFF) != expected[i]) {
                return false;
            }
        }
        return true;
    }
}
