package com.enterprise.openfinance.consentauthorization.infrastructure.security;

public class DpopValidationException extends RuntimeException {

    public DpopValidationException(String message) {
        super(message);
    }
}
