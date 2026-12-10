package com.pramod.common.exception;

import org.springframework.http.HttpStatus;

/** The requested resource does not exist, or the caller may not know that it does (404). */
public class ResourceNotFoundException extends ApiException {

    public ResourceNotFoundException(String resource, String id) {
        super(HttpStatus.NOT_FOUND, resource + " not found: " + id);
    }
}
