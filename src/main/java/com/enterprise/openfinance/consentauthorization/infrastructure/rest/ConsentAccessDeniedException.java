package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

/** The authenticated caller may see the consent but not perform this operation (HTTP 403). */
public class ConsentAccessDeniedException extends RuntimeException {

    public ConsentAccessDeniedException(String message) {
        super(message);
    }
}
