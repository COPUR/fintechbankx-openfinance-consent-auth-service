package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;

import java.time.Instant;
import java.util.Set;

/**
 * @param accountIds          accounts the PSU selected when authorizing; empty = no account access
 * @param requestedAccountIds accounts the TPP asked for at creation (not a grant)
 * @param fullBalancesGranted read-only: true only when the PSU explicitly allowed full
 *                            balance amounts when authorizing; false = balances masked
 */
public record ConsentResponse(
        String consentId,
        String customerId,
        String participantId,
        Set<String> scopes,
        Set<String> accountIds,
        Set<String> requestedAccountIds,
        boolean fullBalancesGranted,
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
