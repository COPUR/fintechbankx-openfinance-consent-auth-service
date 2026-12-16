package com.enterprise.openfinance.consentauthorization.domain.command;

import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileDeclaration;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpControlParameters;

import java.time.Instant;
import java.util.Set;

/**
 * The TPP's consent request.
 *
 * @param vrpControlParameters optional limits of a VRP consent (needs the InitiateVRP scope);
 *                             null = none declared
 * @param bulkFileDeclaration  optional bulk file of a bulk consent (needs the
 *                             InitiateBulkPayments scope); null = none declared. At most one
 *                             of the two; both are fixed from creation.
 */
public record CreateConsentCommand(
        String customerId,
        String participantId,
        Set<String> scopes,
        Set<String> accountIds,
        String purpose,
        Instant expiresAt,
        VrpControlParameters vrpControlParameters,
        BulkFileDeclaration bulkFileDeclaration
) {
    public CreateConsentCommand {
        if (isBlank(customerId)) {
            throw new IllegalArgumentException("customerId is required");
        }
        if (isBlank(participantId)) {
            throw new IllegalArgumentException("participantId is required");
        }
        if (scopes == null || scopes.isEmpty()) {
            throw new IllegalArgumentException("at least one scope is required");
        }
        accountIds = accountIds == null ? Set.of() : Set.copyOf(accountIds);
        if (isBlank(purpose)) {
            throw new IllegalArgumentException("purpose is required");
        }
        if (expiresAt == null) {
            throw new IllegalArgumentException("expiresAt is required");
        }
    }

    /** Consent without declared payment controls (both are optional in the API). */
    public CreateConsentCommand(String customerId, String participantId, Set<String> scopes, Set<String> accountIds,
                                String purpose, Instant expiresAt) {
        this(customerId, participantId, scopes, accountIds, purpose, expiresAt, null, null);
    }

    /** Consent without an account-level binding (accountIds is optional in the API). */
    public CreateConsentCommand(String customerId, String participantId, Set<String> scopes, String purpose, Instant expiresAt) {
        this(customerId, participantId, scopes, Set.of(), purpose, expiresAt);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
