package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

/**
 * The consent does not exist or the caller may not see it (HTTP 404). Both answer
 * the same constant body, so a caller cannot tell another participant's consent
 * from an unknown id.
 */
public class ConsentNotFoundException extends RuntimeException {

    public ConsentNotFoundException() {
        super("consent not found");
    }
}
