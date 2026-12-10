package com.pramod.common.time;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

public final class Timestamps {

    private Timestamps() {
    }

    /**
     * The current time at millisecond precision, which is all a MongoDB date stores.
     * Truncating up front means the value a service returns right after a write is the same
     * one it reads back later, so pagination cursors built from either are identical.
     */
    public static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }
}
