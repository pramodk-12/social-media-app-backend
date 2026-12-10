package com.pramod.common.exception;

import org.springframework.http.HttpStatus;

/** The caller could not be authenticated (401). */
public class UnauthorizedException extends ApiException {

    public UnauthorizedException(String message) {
        super(HttpStatus.UNAUTHORIZED, message);
    }
}
