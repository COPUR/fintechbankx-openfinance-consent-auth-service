package com.enterprise.openfinance.consentauthorization.application;

import java.time.Duration;

/** Lifetimes the authorization-code flow applies; bound from configuration by the infrastructure layer. */
public record PkceTokenPolicy(Duration authorizationCodeTtl, Duration accessTokenTtl, Duration refreshTokenTtl) {

    public PkceTokenPolicy {
        if (authorizationCodeTtl == null || accessTokenTtl == null || refreshTokenTtl == null
                || authorizationCodeTtl.isNegative() || authorizationCodeTtl.isZero()
                || accessTokenTtl.isNegative() || accessTokenTtl.isZero()) {
            throw new IllegalArgumentException("token lifetimes must be positive");
        }
    }

    public static PkceTokenPolicy defaults() {
        return new PkceTokenPolicy(Duration.ofMinutes(5), Duration.ofMinutes(15), Duration.ofHours(12));
    }
}
