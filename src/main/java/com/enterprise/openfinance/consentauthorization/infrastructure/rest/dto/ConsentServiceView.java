package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;

import java.time.Instant;
import java.util.List;

/**
 * What a payment service needs to decide whether it may act under a consent.
 * No purpose, timestamps or revocation text. {@code usable} is true only for an
 * AUTHORIZED consent that has not expired. {@code fullBalancesGranted} is true only
 * when the customer explicitly allowed full balance amounts; false = masked.
 */
public record ConsentServiceView(
        String consentId,
        String participantId,
        String customerId,
        List<String> scopes,
        List<String> accountIds,
        boolean fullBalancesGranted,
        ConsentStatus status,
        Instant expiresAt,
        boolean usable
) {
    public static ConsentServiceView from(Consent consent, Instant now) {
        boolean usable = consent.isActive(now); // also moves a lapsed consent to EXPIRED
        return new ConsentServiceView(
                consent.getConsentId(),
                consent.getParticipantId(),
                consent.getCustomerId(),
                consent.getScopes().stream().sorted().toList(),
                consent.getAccountIds().stream().sorted().toList(),
                consent.isFullBalancesGranted(),
                consent.getStatus(),
                consent.getExpiresAt(),
                usable);
    }
}
