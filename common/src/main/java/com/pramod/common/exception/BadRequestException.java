package com.pramod.common.exception;

import org.springframework.http.HttpStatus;

/** The request is well-formed but breaks a business rule (400). */
public class BadRequestException extends ApiException {

    public BadRequestException(String message) {
        super(HttpStatus.BAD_REQUEST, message);
    }
}
