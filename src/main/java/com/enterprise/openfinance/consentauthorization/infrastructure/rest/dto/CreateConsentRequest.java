package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Set;

/**
 * @param accountIds optional internal account ids the TPP requests (never raw account
 *                   numbers). A request, not a grant: the PSU selects a subset when
 *                   authorizing and only that selection is bound to the consent.
 */
public record CreateConsentRequest(
        @NotBlank String customerId,
        @NotBlank String participantId,
        @NotEmpty Set<String> scopes,
        @Size(max = 100) Set<@NotBlank @Size(max = 64) String> accountIds,
        @NotBlank String purpose,
        @NotNull Instant expiresAt
) {
    /** Request without an account binding. */
    public CreateConsentRequest(String customerId, String participantId, Set<String> scopes, String purpose, Instant expiresAt) {
        this(customerId, participantId, scopes, null, purpose, expiresAt);
    }
}
