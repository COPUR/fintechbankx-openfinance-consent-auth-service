package com.enterprise.openfinance.consentauthorization.domain.event;

import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileDeclaration;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpControlParameters;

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
 * false means balances are masked. {@code vrpControlParameters} and
 * {@code bulkFileDeclaration} are what the TPP declared at creation, unchanged on every
 * later fact; null when the consent has none (then they are not published at all).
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
        VrpControlParameters vrpControlParameters,
        BulkFileDeclaration bulkFileDeclaration,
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
                consent.getVrpControlParameters().orElse(null),
                consent.getBulkFileDeclaration().orElse(null),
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
