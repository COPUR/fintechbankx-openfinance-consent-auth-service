package com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.exception;

public class InternalTokenUnauthorizedException extends RuntimeException {

    public InternalTokenUnauthorizedException(String message) {
        super(message);
    }
}

