package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Set;

/**
 * @param accountIds          accounts the PSU selected when authorizing; empty = no account access
 * @param requestedAccountIds accounts the TPP asked for at creation (not a grant)
 * @param fullBalancesGranted read-only: true only when the PSU explicitly allowed full
 *                            balance amounts when authorizing; false = balances masked
 * @param vrpControlParameters read-only after creation: the VRP limits the TPP declared and
 *                             the customer authorises; the key is absent when none were declared
 * @param bulkFileDeclaration  read-only after creation: the declared bulk file; the key is
 *                             absent when none was declared
 */
public record ConsentResponse(
        String consentId,
        String customerId,
        String participantId,
        Set<String> scopes,
        Set<String> accountIds,
        Set<String> requestedAccountIds,
        boolean fullBalancesGranted,
        @JsonInclude(JsonInclude.Include.NON_NULL) VrpControlParametersView vrpControlParameters,
        @JsonInclude(JsonInclude.Include.NON_NULL) BulkFileDeclarationView bulkFileDeclaration,
        String purpose,
        ConsentStatus status,
        Instant createdAt,
        Instant expiresAt,
        Instant authorizedAt,
        Instant revokedAt,
        String revocationReason,
        boolean active
) {
    public static ConsentResponse from(Consent consent, Instant now) {
        return new ConsentResponse(
                consent.getConsentId(),
                consent.getCustomerId(),
                consent.getParticipantId(),
                consent.getScopes(),
                consent.getAccountIds(),
                consent.getRequestedAccountIds(),
                consent.isFullBalancesGranted(),
                VrpControlParametersView.from(consent.getVrpControlParameters().orElse(null)),
                BulkFileDeclarationView.from(consent.getBulkFileDeclaration().orElse(null)),
                consent.getPurpose(),
                consent.getStatus(),
                consent.getCreatedAt(),
                consent.getExpiresAt(),
                consent.getAuthorizedAt(),
                consent.getRevokedAt(),
                consent.getRevocationReason(),
                consent.isActive(now));
    }
}
