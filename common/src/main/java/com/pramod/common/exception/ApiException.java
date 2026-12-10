package com.pramod.common.exception;

import org.springframework.http.HttpStatus;

/**
 * An error the client caused and can act on. The global exception handler turns each
 * subclass into an RFC 9457 problem response carrying that subclass's status code.
 */
public abstract class ApiException extends RuntimeException {

    private final HttpStatus status;

    protected ApiException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
