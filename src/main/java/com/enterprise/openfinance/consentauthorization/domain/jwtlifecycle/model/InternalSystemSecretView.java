package com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model;

import java.time.Instant;

public record InternalSystemSecretView(
        String secretKey,
        String maskedValue,
        String classification,
        long version,
        Instant createdAt,
        Instant updatedAt
) {
}
