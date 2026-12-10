package com.pramod.common.exception;

import org.springframework.http.HttpStatus;

/**
 * The caller is authenticated but may not act on this resource (403).
 * Use it only for resources everyone can already see; for private ones, answer
 * with {@link ResourceNotFoundException} so their existence isn't revealed.
 */
public class ForbiddenException extends ApiException {

    public ForbiddenException(String message) {
        super(HttpStatus.FORBIDDEN, message);
    }
}
