package com.pramod.common.exception;

import org.springframework.http.HttpStatus;

/**
 * The request is understood but cannot be applied as sent (422), e.g. an Idempotency-Key reused
 * for a different request body.
 */
public class UnprocessableException extends ApiException {

    public UnprocessableException(String message) {
        super(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }
}
