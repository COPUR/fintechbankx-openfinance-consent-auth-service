package com.enterprise.openfinance.consentauthorization.infrastructure.persistence;

import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileDeclaration;
import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileType;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpControlParameters;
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
import org.hibernate.annotations.BatchSize;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Row of sc_of_consent_authorization.consents (schema from hibernate.default_schema).
 * Scopes and the TPP's requested accounts are fixed at creation. The bound accounts
 * (consent_accounts) and the full-balances grant are written once, when the PSU
 * authorizes; lifecycle changes bump {@code version}. The declared payment controls
 * (VRP control parameters with consent_vrp_periodic_limits, or the bulk file declaration;
 * V10) are written with the new row only: their columns are not updatable and
 * {@link #merge(Consent)} never touches them. NULL columns = none declared.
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
    @BatchSize(size = 50)
    @CollectionTable(name = "consent_scopes", joinColumns = @JoinColumn(name = "consent_id"))
    @Column(name = "scope", nullable = false, length = 80)
    private Set<String> scopes = new LinkedHashSet<>();

    /** PSU-selected accounts the consent covers; empty = no account access. */
    @ElementCollection(fetch = FetchType.EAGER)
    @BatchSize(size = 50)
    @CollectionTable(name = "consent_accounts", joinColumns = @JoinColumn(name = "consent_id"))
    @Column(name = "account_id", nullable = false, length = 64)
    private Set<String> accountIds = new LinkedHashSet<>();

    /** Accounts the TPP requested at creation (not a grant). */
    @ElementCollection(fetch = FetchType.EAGER)
    @BatchSize(size = 50)
    @CollectionTable(name = "consent_requested_accounts", joinColumns = @JoinColumn(name = "consent_id"))
    @Column(name = "account_id", nullable = false, length = 64)
    private Set<String> requestedAccountIds = new LinkedHashSet<>();

    /** True only when the PSU explicitly allowed full balance amounts; false = masked (V9). */
    @Column(name = "full_balances_granted", nullable = false)
    private boolean fullBalancesGranted;

    // VRP control parameters declared at creation (V10); all NULL = none.
    @Column(name = "vrp_maximum_individual_amount", updatable = false, precision = 19, scale = 4)
    private BigDecimal vrpMaximumIndividualAmount;

    @Column(name = "vrp_currency", updatable = false, length = 3)
    private String vrpCurrency;

    @Column(name = "vrp_valid_from", updatable = false)
    private Instant vrpValidFrom;

    @Column(name = "vrp_valid_to", updatable = false)
    private Instant vrpValidTo;

    @ElementCollection(fetch = FetchType.EAGER)
    @BatchSize(size = 50)
    @CollectionTable(name = "consent_vrp_periodic_limits", joinColumns = @JoinColumn(name = "consent_id"))
    private Set<VrpPeriodicLimitEmbeddable> vrpPeriodicLimits = new LinkedHashSet<>();

    // Bulk file declared at creation (V10); all NULL = none.
    @Column(name = "bulk_file_hash", updatable = false, length = 64)
    private String bulkFileHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "bulk_file_type", updatable = false, length = 16)
    private BulkFileType bulkFileType;

    @Column(name = "bulk_transaction_count", updatable = false)
    private Integer bulkTransactionCount;

    @Column(name = "bulk_control_sum", updatable = false, precision = 19, scale = 4)
    private BigDecimal bulkControlSum;

    @Column(name = "bulk_currency", updatable = false, length = 3)
    private String bulkCurrency;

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
        entity.requestedAccountIds.addAll(consent.getRequestedAccountIds());
        consent.getVrpControlParameters().ifPresent(vrp -> {
            entity.vrpMaximumIndividualAmount = vrp.maximumIndividualAmount();
            entity.vrpCurrency = vrp.currency();
            entity.vrpValidFrom = vrp.validFrom();
            entity.vrpValidTo = vrp.validTo();
            vrp.periodicLimits().forEach(limit -> entity.vrpPeriodicLimits.add(VrpPeriodicLimitEmbeddable.fromDomain(limit)));
        });
        consent.getBulkFileDeclaration().ifPresent(bulk -> {
            entity.bulkFileHash = bulk.fileHash();
            entity.bulkFileType = bulk.fileType();
            entity.bulkTransactionCount = bulk.transactionCount();
            entity.bulkControlSum = bulk.controlSum();
            entity.bulkCurrency = bulk.currency();
        });
        // version stays null so Spring Data persists (not merges) the new row; Hibernate starts it at 0.
        entity.merge(consent);
        return entity;
    }

    void merge(Consent consent) {
        purpose = consent.getPurpose();
        expiresAt = consent.getExpiresAt();
        status = consent.getStatus();
        fullBalancesGranted = consent.isFullBalancesGranted();
        authorizedAt = consent.getAuthorizedAt();
        revokedAt = consent.getRevokedAt();
        revocationReason = consent.getRevocationReason();
        if (!accountIds.equals(consent.getAccountIds())) {
            accountIds.clear();
            accountIds.addAll(consent.getAccountIds());
        }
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
                requestedAccountIds,
                accountIds,
                fullBalancesGranted,
                vrpControlParameters(),
                bulkFileDeclaration(),
                purpose,
                createdAt,
                expiresAt,
                status,
                authorizedAt,
                revokedAt,
                revocationReason,
                getVersion());
    }

    private VrpControlParameters vrpControlParameters() {
        if (vrpMaximumIndividualAmount == null) {
            if (!vrpPeriodicLimits.isEmpty()) {
                throw new IllegalStateException("consent row has VRP periodic limits without VRP control parameters");
            }
            return null;
        }
        return new VrpControlParameters(vrpMaximumIndividualAmount, vrpCurrency,
                vrpPeriodicLimits.stream().map(VrpPeriodicLimitEmbeddable::toDomain).toList(), vrpValidFrom, vrpValidTo);
    }

    private BulkFileDeclaration bulkFileDeclaration() {
        if (bulkFileHash == null) {
            return null;
        }
        return new BulkFileDeclaration(bulkFileHash, bulkFileType, bulkTransactionCount, bulkControlSum, bulkCurrency);
    }
}
