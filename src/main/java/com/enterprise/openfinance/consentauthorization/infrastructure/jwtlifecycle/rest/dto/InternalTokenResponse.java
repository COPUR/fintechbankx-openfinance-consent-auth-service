package com.enterprise.openfinance.consentauthorization.infrastructure.jwtlifecycle.rest.dto;

import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenIssueResult;

import java.time.Instant;

public record InternalTokenResponse(
        String token,
        String tokenType,
        long expiresIn,
        Instant issuedAt,
        Instant expiresAt
) {
    public static InternalTokenResponse from(InternalTokenIssueResult token) {
        return new InternalTokenResponse(
                token.accessToken(),
                token.tokenType(),
                token.expiresInSeconds(),
                token.issuedAt(),
                token.expiresAt()
        );
    }
}

