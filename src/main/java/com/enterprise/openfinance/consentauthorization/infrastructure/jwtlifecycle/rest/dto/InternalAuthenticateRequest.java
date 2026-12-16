package com.enterprise.openfinance.consentauthorization.infrastructure.jwtlifecycle.rest.dto;

import jakarta.validation.constraints.NotBlank;

public record InternalAuthenticateRequest(
        @NotBlank String username,
        @NotBlank String password
) {
}

