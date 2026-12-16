package com.enterprise.openfinance.consentauthorization.infrastructure.jwtlifecycle.rest.dto;

import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalSystemSecretView;

import java.time.Instant;

public record InternalSystemSecretResponse(
        String secretKey,
        String maskedValue,
        String classification,
        long version,
        Instant createdAt,
        Instant updatedAt
) {
    public static InternalSystemSecretResponse from(InternalSystemSecretView view) {
        return new InternalSystemSecretResponse(
                view.secretKey(),
                view.maskedValue(),
                view.classification(),
                view.version(),
                view.createdAt(),
                view.updatedAt()
        );
    }
}
