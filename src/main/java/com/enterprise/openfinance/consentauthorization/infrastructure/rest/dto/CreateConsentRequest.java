package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import jakarta.validation.Valid;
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
 * @param vrpControlParameters optional limits of a VRP consent (InitiateVRP scope); fixed
 *                             from creation and shown to the customer when authorizing
 * @param bulkFileDeclaration  optional bulk file of a bulk consent (InitiateBulkPayments
 *                             scope); fixed from creation. At most one of the two.
 */
public record CreateConsentRequest(
        @NotBlank String customerId,
        @NotBlank String participantId,
        @NotEmpty Set<String> scopes,
        @Size(max = 100) Set<@NotBlank @Size(max = 64) String> accountIds,
        @NotBlank String purpose,
        @NotNull Instant expiresAt,
        @Valid VrpControlParametersRequest vrpControlParameters,
        @Valid BulkFileDeclarationRequest bulkFileDeclaration
) {
    /** Request without declared payment controls. */
    public CreateConsentRequest(String customerId, String participantId, Set<String> scopes, Set<String> accountIds,
                                String purpose, Instant expiresAt) {
        this(customerId, participantId, scopes, accountIds, purpose, expiresAt, null, null);
    }

    /** Request without an account binding. */
    public CreateConsentRequest(String customerId, String participantId, Set<String> scopes, String purpose, Instant expiresAt) {
        this(customerId, participantId, scopes, null, purpose, expiresAt);
    }
}
