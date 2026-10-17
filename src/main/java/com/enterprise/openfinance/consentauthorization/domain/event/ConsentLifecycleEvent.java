package com.enterprise.openfinance.consentauthorization.domain.event;

import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Past-tense fact about a consent, raised after the consent was saved so that
 * {@code aggregateVersion} is the persisted version. Carries ids and facts only:
 * no names, no raw account numbers and no revocation free text.
 * {@code accountIds} are the accounts the PSU selected when authorizing (never the
 * TPP's request); empty means no account access. {@code fullBalancesGranted} is
 * true only when the PSU explicitly allowed full balance amounts when authorizing;
 * false means balances are masked.
 */
public record ConsentLifecycleEvent(
        UUID eventId,
        ConsentEventType eventType,
        String consentId,
        String customerId,
        String participantId,
        List<String> scopes,
        List<String> accountIds,
        boolean fullBalancesGranted,
        String purpose,
        ConsentStatus status,
        Instant createdAt,
        Instant expiresAt,
        Instant authorizedAt,
        Instant revokedAt,
        long aggregateVersion,
        Instant occurredAt) {

    public ConsentLifecycleEvent {
        scopes = scopes.stream().sorted().toList();
        accountIds = accountIds.stream().sorted().toList();
    }

    public static ConsentLifecycleEvent from(Consent consent, ConsentEventType eventType, Instant occurredAt) {
        // One event per (consent, transition, version): a retried write maps to the same id.
        String identity = consent.getConsentId() + ':' + eventType + ':' + consent.getVersion();
        return new ConsentLifecycleEvent(
                UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)),
                eventType,
                consent.getConsentId(),
                consent.getCustomerId(),
                consent.getParticipantId(),
                List.copyOf(consent.getScopes()),
                List.copyOf(consent.getAccountIds()),
                consent.isFullBalancesGranted(),
                consent.getPurpose(),
                consent.getStatus(),
                consent.getCreatedAt(),
                consent.getExpiresAt(),
                consent.getAuthorizedAt(),
                consent.getRevokedAt(),
                consent.getVersion(),
                occurredAt);
    }
}
