package com.pramod.common.security;

/**
 * Identity headers set by the API gateway after JWT validation.
 * The gateway strips any client-supplied values before setting them.
 */
public final class GatewayHeaders {
    public static final String USER_ID = "X-User-Id";
    public static final String USER_NAME = "X-User-Name";

    private GatewayHeaders() {
    }
}
