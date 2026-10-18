package com.enterprise.openfinance.consentauthorization.domain.model;

import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.exception.AccountSelectionNotPermittedException;
import com.enterprise.openfinance.consentauthorization.domain.port.out.AccountOwnershipPort;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A PSU's consent for a TPP (participant) to use scopes, optionally on accounts.
 *
 * <p>Accounts: the TPP only <em>requests</em> accounts at creation
 * ({@link #getRequestedAccountIds()}). The consent is <em>bound</em> to accounts
 * only when the PSU authorizes it and selects them ({@link #getAccountIds()}).
 * The selection must be held by the PSU ({@link AccountOwnershipPort}), must be
 * a non-empty subset of the request when the TPP requested any, and is required
 * for account-reading scopes. An empty {@code accountIds} always means
 * <strong>no account access</strong>, never "all accounts".
 *
 * <p>Lifetime: a consent lasts at most {@link #MAX_VALIDITY} (365 days, the owner's
 * cap), which is within the retention of the evt.of.consent.v1 topic (366 days),
 * so a consumer rebuilding from the earliest offset sees every consent that can
 * still be active. Raising the maximum requires raising the topic retention with it.
 *
 * <p>Balances: amounts are masked unless the PSU explicitly allows full balance
 * amounts when authorizing ({@link #isFullBalancesGranted()}). Fail closed: the
 * grant is false at creation, stays false unless the PSU asks for it in
 * {@link #authorize(Set, boolean, AccountOwnershipPort, Instant)}, requires the
 * READBALANCES scope and is fixed once the consent is authorized. Neither the TPP
 * nor any other caller can set it.
 *
 * <p>Payment controls: the TPP may declare {@link VrpControlParameters} (needs the
 * INITIATEVRP scope) or a {@link BulkFileDeclaration} (needs the INITIATEBULKPAYMENTS
 * scope) at creation, never both. VRP validity must end by the consent's expiresAt; it
 * may start before creation, since no payment runs before authorization. The PSU sees them and authorises them as declared. Both are
 * fixed from creation: no method replaces them and authorization does not change them
 * (owner decision "PSU authorises both", 2026-10-08). Absent means none was declared.
 */
public final class Consent {

    /** Longest consent lifetime; the evt.of.consent.v1 topic retention (366 days) must not be shorter. */
    public static final Duration MAX_VALIDITY = Duration.ofDays(365);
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
            "READATMS",
            "READMETADATA"
    );

    /** The only scope under which the PSU may allow full (unmasked) balance amounts. */
    private static final String READ_BALANCES = "READBALANCES";
    /** The scope a consent with VRP control parameters must have. */
    private static final String INITIATE_VRP = "INITIATEVRP";
    /** The scope a consent with a bulk file declaration must have. */
    private static final String INITIATE_BULK_PAYMENTS = "INITIATEBULKPAYMENTS";

    /** Scopes that read account data; they need at least one PSU-selected account. */
    private static final Set<String> ACCOUNT_READING_SCOPES = Set.of(
            "READACCOUNTS",
            "READBALANCES",
            "READTRANSACTIONS",
            "READBENEFICIARIES",
            "READDIRECTDEBITS",
            "READSTANDINGORDERS",
            "READPARTIES",
            "READSCHEDULEDPAYMENTS",
            "READMETADATA"
    );

    private final String consentId;
    private final String customerId;
    private final String participantId;
    private final Set<String> scopes;
    private final Set<String> requestedAccountIds;
    private Set<String> accountIds;
    private boolean fullBalancesGranted;
    private final VrpControlParameters vrpControlParameters;
    private final BulkFileDeclaration bulkFileDeclaration;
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
            Set<String> requestedAccountIds,
            Set<String> accountIds,
            VrpControlParameters vrpControlParameters,
            BulkFileDeclaration bulkFileDeclaration,
            String purpose,
            Instant createdAt,
            Instant expiresAt) {
        this.consentId = consentId;
        this.customerId = customerId;
        this.participantId = participantId;
        this.scopes = Set.copyOf(scopes);
        this.requestedAccountIds = Set.copyOf(requestedAccountIds);
        this.accountIds = Set.copyOf(accountIds);
        this.vrpControlParameters = vrpControlParameters;
        this.bulkFileDeclaration = bulkFileDeclaration;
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
        if (command.expiresAt().isAfter(now.plus(MAX_VALIDITY))) {
            throw new IllegalArgumentException("expiresAt must be at most 365 days after creation");
        }

        Set<String> normalizedScopes = new LinkedHashSet<>();
        for (String scope : command.scopes()) {
            String normalizedScope = normalizeScope(scope);
            if (!SUPPORTED_SCOPES.contains(normalizedScope)) {
                throw new IllegalArgumentException("invalid scope: " + scope);
            }
            normalizedScopes.add(normalizedScope);
        }
        checkPaymentControls(normalizedScopes, command.vrpControlParameters(), command.bulkFileDeclaration(),
                now, command.expiresAt());

        return new Consent(
                "CONSENT-" + UUID.randomUUID().toString().toUpperCase(),
                command.customerId().trim(),
                command.participantId().trim(),
                normalizedScopes,
                normalizeAccountIds(command.accountIds()),
                Set.of(),
                command.vrpControlParameters(),
                command.bulkFileDeclaration(),
                command.purpose().trim(),
                now,
                command.expiresAt());
    }

    /**
     * Rebuilds a consent from persisted state. {@code version} is the persistence
     * store's optimistic-lock version; it becomes the public aggregateVersion.
     * {@code requestedAccountIds} are the TPP's request, {@code accountIds} the
     * PSU-selected binding (empty = no account access). The consent is restored
     * without a full-balances grant (balances masked).
     */
    public static Consent restore(
            String consentId,
            String customerId,
            String participantId,
            Set<String> scopes,
            Set<String> requestedAccountIds,
            Set<String> accountIds,
            String purpose,
            Instant createdAt,
            Instant expiresAt,
            ConsentStatus status,
            Instant authorizedAt,
            Instant revokedAt,
            String revocationReason,
            long version) {
        return restore(consentId, customerId, participantId, scopes, requestedAccountIds, accountIds, false, purpose,
                createdAt, expiresAt, status, authorizedAt, revokedAt, revocationReason, version);
    }

    /**
     * Rebuilds a consent from persisted state, including the PSU's persisted
     * full-balances grant ({@code fullBalancesGranted}; false = balances masked), without
     * declared payment controls.
     */
    public static Consent restore(
            String consentId,
            String customerId,
            String participantId,
            Set<String> scopes,
            Set<String> requestedAccountIds,
            Set<String> accountIds,
            boolean fullBalancesGranted,
            String purpose,
            Instant createdAt,
            Instant expiresAt,
            ConsentStatus status,
            Instant authorizedAt,
            Instant revokedAt,
            String revocationReason,
            long version) {
        return restore(consentId, customerId, participantId, scopes, requestedAccountIds, accountIds, fullBalancesGranted,
                null, null, purpose, createdAt, expiresAt, status, authorizedAt, revokedAt, revocationReason, version);
    }

    /**
     * Rebuilds a consent from persisted state, including the payment controls the TPP
     * declared at creation ({@code vrpControlParameters}, {@code bulkFileDeclaration};
     * null = none declared). They are restored as stored: the creation-time scope and
     * lifetime checks are not repeated.
     */
    public static Consent restore(
            String consentId,
            String customerId,
            String participantId,
            Set<String> scopes,
            Set<String> requestedAccountIds,
            Set<String> accountIds,
            boolean fullBalancesGranted,
            VrpControlParameters vrpControlParameters,
            BulkFileDeclaration bulkFileDeclaration,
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
                requestedAccountIds == null ? Set.of() : requestedAccountIds,
                accountIds == null ? Set.of() : accountIds,
                vrpControlParameters,
                bulkFileDeclaration,
                purpose.trim(),
                createdAt,
                expiresAt);
        consent.status = status;
        consent.fullBalancesGranted = fullBalancesGranted;
        consent.authorizedAt = authorizedAt;
        consent.revokedAt = revokedAt;
        consent.revocationReason = revocationReason;
        consent.version = version;
        return consent;
    }

    /**
     * Creation-time rules for the declared payment controls: at most one of the two, each
     * only with its payment scope, and the VRP validity ending by expiresAt (validFrom has
     * no lower bound: no payment runs before authorization).
     */
    private static void checkPaymentControls(Set<String> scopes, VrpControlParameters vrp, BulkFileDeclaration bulk,
                                             Instant createdAt, Instant expiresAt) {
        if (vrp != null && bulk != null) {
            throw new IllegalArgumentException(
                    "a consent carries either vrpControlParameters or bulkFileDeclaration, not both");
        }
        if (vrp != null && !scopes.contains(INITIATE_VRP)) {
            throw new IllegalArgumentException("vrpControlParameters require the InitiateVRP scope");
        }
        if (bulk != null && !scopes.contains(INITIATE_BULK_PAYMENTS)) {
            throw new IllegalArgumentException("bulkFileDeclaration requires the InitiateBulkPayments scope");
        }
        if (vrp != null && !vrp.endsBy(expiresAt)) {
            throw new IllegalArgumentException(
                    "vrpControlParameters validTo must not be after the consent's expiresAt");
        }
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

    /**
     * The PSU authorizes the consent with the accounts they selected and without
     * allowing full balance amounts (balances stay masked).
     *
     * @see #authorize(Set, boolean, AccountOwnershipPort, Instant)
     */
    public void authorize(Set<String> selectedAccountIds, AccountOwnershipPort ownership, Instant at) {
        authorize(selectedAccountIds, false, ownership, at);
    }

    /**
     * The PSU authorizes the consent, binds it to the accounts they selected and
     * decides whether balances may be shown in full. Repeating the same selection
     * and the same grant on an authorized consent is a no-op; a different selection
     * or a different grant is rejected (both are fixed once authorized).
     *
     * @param selectedAccountIds accounts the PSU selected (empty = no account access)
     * @param fullBalances       true only when the PSU explicitly allowed full balance
     *                           amounts; requires the READBALANCES scope
     * @param ownership          answers whether the PSU holds each selected account
     */
    public void authorize(Set<String> selectedAccountIds, boolean fullBalances, AccountOwnershipPort ownership, Instant at) {
        if (status == ConsentStatus.REVOKED) {
            throw new IllegalStateException("cannot authorize a revoked consent");
        }
        if (isExpired(at)) {
            status = ConsentStatus.EXPIRED;
            throw new IllegalStateException("cannot authorize an expired consent");
        }
        Set<String> selection = normalizeAccountIds(selectedAccountIds);
        if (fullBalances && !scopes.contains(READ_BALANCES)) {
            throw new IllegalArgumentException("fullBalances requires the ReadBalances scope");
        }
        if (status == ConsentStatus.AUTHORIZED) {
            if (!selection.equals(accountIds)) {
                throw new IllegalStateException("consent is already authorized; its accounts cannot be changed");
            }
            if (fullBalances != fullBalancesGranted) {
                throw new IllegalStateException("consent is already authorized; its full-balances grant cannot be changed");
            }
            return;
        }
        checkSelection(selection, ownership);
        accountIds = Set.copyOf(selection);
        fullBalancesGranted = fullBalances;
        status = ConsentStatus.AUTHORIZED;
        authorizedAt = at;
    }

    private void checkSelection(Set<String> selection, AccountOwnershipPort ownership) {
        if (selection.isEmpty() && (readsAccounts() || !requestedAccountIds.isEmpty())) {
            throw new IllegalArgumentException("select at least one account to authorize this consent");
        }
        if (!requestedAccountIds.isEmpty() && !requestedAccountIds.containsAll(selection)) {
            throw new IllegalArgumentException("selected accounts must be among those requested by the participant");
        }
        if (selection.isEmpty()) {
            return;
        }
        for (String accountId : selection) {
            if (!ownership.isOwnedBy(customerId, accountId)) {
                throw new AccountSelectionNotPermittedException("a selected account is not held by the customer");
            }
        }
    }

    /** True when a scope of this consent reads account data. */
    public boolean readsAccounts() {
        for (String scope : scopes) {
            if (ACCOUNT_READING_SCOPES.contains(scope)) {
                return true;
            }
        }
        return false;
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

    /**
     * The expiry transition on its own, for the scheduled sweep: a PENDING or AUTHORIZED
     * consent whose expiresAt is at or before {@code now} becomes EXPIRED. Returns true
     * only when this call made the transition (never for REVOKED or already EXPIRED).
     */
    public boolean expireIfDue(Instant now) {
        if ((status == ConsentStatus.PENDING || status == ConsentStatus.AUTHORIZED) && isExpired(now)) {
            status = ConsentStatus.EXPIRED;
            return true;
        }
        return false;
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

    /**
     * The owning TPP, the owning PSU (first-party channel) and internal (read-only)
     * services may see the consent. A TPP token that carries the PSU's customer id
     * still sees only its own consents.
     */
    public boolean isVisibleTo(ConsentParty party) {
        return party.internalService() || party.isParticipant(participantId) || party.isCustomer(customerId);
    }

    /** True when the consent was requested by this TPP client (OAuth client_id). */
    public boolean isIssuedTo(String clientId) {
        return clientId != null && participantId.equals(clientId.trim());
    }

    /** Only the PSU the consent belongs to, in the first-party channel, can authorize it; never a TPP. */
    public boolean isAuthorizableBy(ConsentParty party) {
        return party.isCustomer(customerId);
    }

    /** The owning TPP or the owning PSU (first-party channel) may revoke; internal services may not. */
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

    /**
     * Accounts the PSU selected when authorizing; the consent covers these and no
     * others. Empty means no account access (always the case before authorization).
     */
    public Set<String> getAccountIds() {
        return accountIds;
    }

    /** Accounts the TPP asked for at creation; not a grant. Empty = the TPP named none. */
    public Set<String> getRequestedAccountIds() {
        return requestedAccountIds;
    }

    /** Optimistic-lock version of the persisted consent (0 before the first save). */
    public long getVersion() {
        return version;
    }

    /**
     * True only when the PSU explicitly allowed full balance amounts when authorizing
     * (always with the READBALANCES scope). False means balances are masked.
     */
    public boolean isFullBalancesGranted() {
        return fullBalancesGranted;
    }

    /** VRP limits the TPP declared at creation and the PSU authorised; empty = none declared. */
    public Optional<VrpControlParameters> getVrpControlParameters() {
        return Optional.ofNullable(vrpControlParameters);
    }

    /** Bulk file the TPP declared at creation and the PSU authorised; empty = none declared. */
    public Optional<BulkFileDeclaration> getBulkFileDeclaration() {
        return Optional.ofNullable(bulkFileDeclaration);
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
