package com.enterprise.openfinance.consentauthorization.domain.model;

import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

public final class Consent {

    static final int MAX_ACCOUNTS = 100;
    static final int MAX_ACCOUNT_ID_LENGTH = 64;

    private static final Pattern SCOPE_SEPARATOR_PATTERN = Pattern.compile("[^A-Z0-9]");

    private static final Set<String> SUPPORTED_SCOPES = Set.of(
            "READACCOUNTS",
            "READBALANCES",
            "READTRANSACTIONS",
            "READBENEFICIARIES",
            "READDIRECTDEBITS",
            "READSTANDINGORDERS",
            "READPARTIES",
            "READSCHEDULEDPAYMENTS",
            "INITIATEPAYMENTS",
            "INITIATEBULKPAYMENTS",
            "INITIATEVRP",
            "READPOLICIES",
            "READPRODUCTS",
            "READATMS"
    );

    private final String consentId;
    private final String customerId;
    private final String participantId;
    private final Set<String> scopes;
    private final Set<String> accountIds;
    private final String purpose;
    private final Instant createdAt;
    private final Instant expiresAt;
    private ConsentStatus status;
    private Instant authorizedAt;
    private Instant revokedAt;
    private String revocationReason;
    private long version;

    private Consent(
            String consentId,
            String customerId,
            String participantId,
            Set<String> scopes,
            Set<String> accountIds,
            String purpose,
            Instant createdAt,
            Instant expiresAt) {
        this.consentId = consentId;
        this.customerId = customerId;
        this.participantId = participantId;
        this.scopes = Set.copyOf(scopes);
        this.accountIds = Set.copyOf(accountIds);
        this.purpose = purpose;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
        this.status = ConsentStatus.PENDING;
    }

    public static Consent create(CreateConsentCommand command, Clock clock) {
        Instant now = Instant.now(clock);
        if (!command.expiresAt().isAfter(now)) {
            throw new IllegalArgumentException("expiresAt must be in the future");
        }

        Set<String> normalizedScopes = new LinkedHashSet<>();
        for (String scope : command.scopes()) {
            String normalizedScope = normalizeScope(scope);
            if (!SUPPORTED_SCOPES.contains(normalizedScope)) {
                throw new IllegalArgumentException("invalid scope: " + scope);
            }
            normalizedScopes.add(normalizedScope);
        }

        return new Consent(
                "CONSENT-" + UUID.randomUUID().toString().toUpperCase(),
                command.customerId().trim(),
                command.participantId().trim(),
                normalizedScopes,
                normalizeAccountIds(command.accountIds()),
                command.purpose().trim(),
                now,
                command.expiresAt());
    }

    /**
     * Rebuilds a consent from persisted state. {@code version} is the persistence
     * store's optimistic-lock version; it becomes the public aggregateVersion.
     */
    public static Consent restore(
            String consentId,
            String customerId,
            String participantId,
            Set<String> scopes,
            Set<String> accountIds,
            String purpose,
            Instant createdAt,
            Instant expiresAt,
            ConsentStatus status,
            Instant authorizedAt,
            Instant revokedAt,
            String revocationReason,
            long version) {
        if (consentId == null || consentId.isBlank()) {
            throw new IllegalArgumentException("consentId is required");
        }
        if (status == null) {
            throw new IllegalArgumentException("status is required");
        }
        Consent consent = new Consent(
                consentId.trim(),
                customerId.trim(),
                participantId.trim(),
                scopes,
                accountIds == null ? Set.of() : accountIds,
                purpose.trim(),
                createdAt,
                expiresAt);
        consent.status = status;
        consent.authorizedAt = authorizedAt;
        consent.revokedAt = revokedAt;
        consent.revocationReason = revocationReason;
        consent.version = version;
        return consent;
    }

    private static Set<String> normalizeAccountIds(Set<String> accountIds) {
        if (accountIds == null || accountIds.isEmpty()) {
            return Set.of();
        }
        if (accountIds.size() > MAX_ACCOUNTS) {
            throw new IllegalArgumentException("a consent can bind at most " + MAX_ACCOUNTS + " accounts");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String accountId : accountIds) {
            if (accountId == null || accountId.isBlank()) {
                throw new IllegalArgumentException("accountId cannot be blank");
            }
            String trimmed = accountId.trim();
            if (trimmed.length() > MAX_ACCOUNT_ID_LENGTH) {
                throw new IllegalArgumentException("accountId must be at most " + MAX_ACCOUNT_ID_LENGTH + " characters");
            }
            normalized.add(trimmed);
        }
        return normalized;
    }

    public void authorize(Instant at) {
        if (status == ConsentStatus.REVOKED) {
            throw new IllegalStateException("cannot authorize a revoked consent");
        }
        if (isExpired(at)) {
            status = ConsentStatus.EXPIRED;
            throw new IllegalStateException("cannot authorize an expired consent");
        }
        if (status == ConsentStatus.AUTHORIZED) {
            return;
        }
        status = ConsentStatus.AUTHORIZED;
        authorizedAt = at;
    }

    public void revoke(String reason, Instant at) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("revocation reason is required");
        }
        if (status == ConsentStatus.REVOKED) {
            return;
        }
        status = ConsentStatus.REVOKED;
        revokedAt = at;
        revocationReason = reason.trim();
    }

    public boolean isExpired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    public boolean isActive(Instant now) {
        if (status != ConsentStatus.REVOKED && isExpired(now)) {
            status = ConsentStatus.EXPIRED;
        }
        if (status != ConsentStatus.AUTHORIZED) {
            return false;
        }
        return true;
    }

    public boolean coversScopes(Set<String> requiredScopes) {
        if (requiredScopes == null || requiredScopes.isEmpty()) {
            return true;
        }

        Set<String> normalizedRequired = new LinkedHashSet<>();
        for (String scope : requiredScopes) {
            normalizedRequired.add(normalizeScope(scope));
        }
        return scopes.containsAll(normalizedRequired);
    }

    /** The owning TPP, the owning PSU and internal (read-only) services may see the consent. */
    public boolean isVisibleTo(ConsentParty party) {
        return party.internalService() || party.isParticipant(participantId) || party.isCustomer(customerId);
    }

    /** True when the consent was requested by this TPP client (OAuth client_id). */
    public boolean isIssuedTo(String clientId) {
        return clientId != null && participantId.equals(clientId.trim());
    }

    /** Only the PSU the consent belongs to can authorize it. */
    public boolean isAuthorizableBy(ConsentParty party) {
        return party.isCustomer(customerId);
    }

    /** The owning TPP or the owning PSU may revoke; internal services may not. */
    public boolean isRevocableBy(ConsentParty party) {
        return party.isParticipant(participantId) || party.isCustomer(customerId);
    }

    private static String normalizeScope(String scope) {
        if (scope == null || scope.isBlank()) {
            throw new IllegalArgumentException("scope cannot be blank");
        }
        String upper = scope.trim().toUpperCase(Locale.ROOT);
        String canonical = SCOPE_SEPARATOR_PATTERN.matcher(upper).replaceAll("");
        if (canonical.isBlank()) {
            throw new IllegalArgumentException("scope cannot be blank");
        }
        return canonical;
    }

    public String getConsentId() {
        return consentId;
    }

    public String getCustomerId() {
        return customerId;
    }

    public String getParticipantId() {
        return participantId;
    }

    public Set<String> getScopes() {
        return scopes;
    }

    /** Accounts the consent is bound to; empty means no account-level binding. */
    public Set<String> getAccountIds() {
        return accountIds;
    }

    /** Optimistic-lock version of the persisted consent (0 before the first save). */
    public long getVersion() {
        return version;
    }

    public String getPurpose() {
        return purpose;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public ConsentStatus getStatus() {
        return status;
    }

    public Instant getAuthorizedAt() {
        return authorizedAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public String getRevocationReason() {
        return revocationReason;
    }
}
