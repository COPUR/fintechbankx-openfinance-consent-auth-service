package com.enterprise.openfinance.consentauthorization.infrastructure.persistence;

import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Row of sc_of_consent_authorization.consents (schema from hibernate.default_schema).
 * Scopes and bound accounts are fixed at creation, so they are written once and
 * never rewritten; only lifecycle columns change and bump {@code version}.
 */
@Entity
@Table(name = "consents")
public class ConsentJpaEntity {

    @Id
    @Column(name = "consent_id", nullable = false, updatable = false, length = 80)
    private String consentId;

    @Column(name = "customer_id", nullable = false, updatable = false, length = 120)
    private String customerId;

    @Column(name = "participant_id", nullable = false, updatable = false, length = 120)
    private String participantId;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "consent_scopes", joinColumns = @JoinColumn(name = "consent_id"))
    @Column(name = "scope", nullable = false, length = 80)
    private Set<String> scopes = new LinkedHashSet<>();

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "consent_accounts", joinColumns = @JoinColumn(name = "consent_id"))
    @Column(name = "account_id", nullable = false, length = 64)
    private Set<String> accountIds = new LinkedHashSet<>();

    @Column(name = "purpose", nullable = false, length = 500)
    private String purpose;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private ConsentStatus status;

    @Column(name = "authorized_at")
    private Instant authorizedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revocation_reason", length = 500)
    private String revocationReason;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected ConsentJpaEntity() {
    }

    static ConsentJpaEntity fromDomain(Consent consent) {
        ConsentJpaEntity entity = new ConsentJpaEntity();
        entity.consentId = consent.getConsentId();
        entity.customerId = consent.getCustomerId();
        entity.participantId = consent.getParticipantId();
        entity.createdAt = consent.getCreatedAt();
        entity.scopes.addAll(consent.getScopes());
        entity.accountIds.addAll(consent.getAccountIds());
        // version stays null so Spring Data persists (not merges) the new row; Hibernate starts it at 0.
        entity.merge(consent);
        return entity;
    }

    void merge(Consent consent) {
        purpose = consent.getPurpose();
        expiresAt = consent.getExpiresAt();
        status = consent.getStatus();
        authorizedAt = consent.getAuthorizedAt();
        revokedAt = consent.getRevokedAt();
        revocationReason = consent.getRevocationReason();
    }

    long getVersion() {
        return version == null ? 0L : version;
    }

    Consent toDomain() {
        return Consent.restore(
                consentId,
                customerId,
                participantId,
                scopes,
                accountIds,
                purpose,
                createdAt,
                expiresAt,
                status,
                authorizedAt,
                revokedAt,
                revocationReason,
                getVersion());
    }
}
