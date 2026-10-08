package com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.port.out;

public interface InternalCredentialPort {

    boolean matches(String username, String password);
}

