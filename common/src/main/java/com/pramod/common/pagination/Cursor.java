package com.pramod.common.pagination;

import com.pramod.common.exception.BadRequestException;
import org.bson.types.ObjectId;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

/**
 * Position of the last item a client has seen: "continue after this one".
 * <p>
 * Sent to clients as an opaque base64url token. They can't build or edit one, so the
 * encoding can change later (say, to sign it or add fields) without breaking them.
 */
public record Cursor(Instant createdAt, String id) {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    public static Cursor of(TimeOrdered item) {
        return new Cursor(item.getCreatedAt(), item.getId());
    }

    public String encode() {
        String raw = createdAt.toEpochMilli() + ":" + id;
        return ENCODER.encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static Cursor decode(String token) {
        try {
            String raw = new String(DECODER.decode(token), StandardCharsets.UTF_8);
            int separator = raw.indexOf(':');
            Instant createdAt = Instant.ofEpochMilli(Long.parseLong(raw.substring(0, separator)));
            String id = raw.substring(separator + 1);
            if (!ObjectId.isValid(id)) {
                throw new IllegalArgumentException("not an ObjectId");
            }
            return new Cursor(createdAt, id);
        } catch (RuntimeException e) {
            throw new BadRequestException("Invalid cursor");
        }
    }
}
