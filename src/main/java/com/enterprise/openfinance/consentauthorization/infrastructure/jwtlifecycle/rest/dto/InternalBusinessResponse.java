package com.enterprise.openfinance.consentauthorization.infrastructure.jwtlifecycle.rest.dto;

import java.time.Instant;

public record InternalBusinessResponse(
        String status,
        String subject,
        Instant issuedAt,
        Instant expiresAt
) {
}

