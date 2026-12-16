package com.enterprise.openfinance.consentauthorization.application;

import com.enterprise.openfinance.consentauthorization.domain.command.AuthorizeConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentEventType;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentManagementUseCase;
import com.enterprise.openfinance.consentauthorization.domain.port.out.AccountOwnershipPort;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentEventPort;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Service
@Transactional
public class ConsentManagementService implements ConsentManagementUseCase {

    private final ConsentStore consentStore;
    private final ConsentEventPort consentEventPort;
    private final AccountOwnershipPort accountOwnership;
    private final Clock clock;
    private final ConsentExpiryService expiry;
    private final ConsentQueryBudget queryBudget;

    public ConsentManagementService(ConsentStore consentStore, ConsentEventPort consentEventPort,
                                    AccountOwnershipPort accountOwnership, Clock clock) {
        this(consentStore, consentEventPort, accountOwnership, clock,
                new ConsentExpiryService(consentStore, consentEventPort, clock),
                ConsentQueryBudget.defaults());
    }

    public ConsentManagementService(ConsentStore consentStore, ConsentEventPort consentEventPort,
                                    AccountOwnershipPort accountOwnership, Clock clock,
                                    ConsentExpiryService expiry) {
        this(consentStore, consentEventPort, accountOwnership, clock, expiry, ConsentQueryBudget.defaults());
    }

    @Autowired
    public ConsentManagementService(ConsentStore consentStore, ConsentEventPort consentEventPort,
                                    AccountOwnershipPort accountOwnership, Clock clock,
                                    ConsentExpiryService expiry, ConsentQueryBudget queryBudget) {
        this.consentStore = consentStore;
        this.consentEventPort = consentEventPort;
        this.accountOwnership = accountOwnership;
        this.clock = clock;
        this.expiry = expiry;
        this.queryBudget = queryBudget == null ? ConsentQueryBudget.defaults() : queryBudget;
    }

    @Override
    public Consent createConsent(CreateConsentCommand command) {
        Consent consent = Consent.create(command, clock);
        Consent saved = consentStore.save(consent);
        publish(saved, ConsentEventType.CREATED, saved.getCreatedAt());
        return saved;
    }

    /**
     * Reads run outside a surrounding transaction: a consent found past its expiry is
     * expired in a transaction of its own (see refreshExpiryState), and a re-read after
     * losing the race to the sweep must see the sweep's committed row, not a cached one.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Optional<Consent> getConsent(String consentId) {
        return consentStore.findById(consentId).map(this::refreshExpiryState);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<Consent> listConsentsByCustomer(String customerId) {
        List<Consent> loaded = consentStore.findByCustomerId(customerId, queryBudget.effectiveListLimit());
        List<Consent> refreshed = new ArrayList<>(loaded.size());
        int persistedExpiries = 0;
        for (Consent consent : loaded) {
            ConsentStatus previousStatus = consent.getStatus();
            boolean allowWrite = persistedExpiries < queryBudget.maxInlineExpiries();
            Consent updated = refreshExpiryState(consent, allowWrite);
            if (allowWrite && previousStatus != ConsentStatus.EXPIRED && updated.getStatus() == ConsentStatus.EXPIRED) {
                persistedExpiries++;
            }
            refreshed.add(updated);
        }
        return refreshed;
    }

    @Override
    @Transactional(noRollbackFor = IllegalStateException.class)
    public Optional<Consent> authorizeConsent(AuthorizeConsentCommand command) {
        return consentStore.findById(command.consentId())
                .map(consent -> {
                    ConsentStatus previousStatus = consent.getStatus();
                    try {
                        consent.authorize(command.selectedAccountIds(), command.fullBalances(), accountOwnership, Instant.now(clock));
                        Consent saved = consentStore.save(consent);
                        if (previousStatus != saved.getStatus()) {
                            publish(saved, ConsentEventType.AUTHORIZED, saved.getAuthorizedAt());
                        }
                        return saved;
                    } catch (RuntimeException exception) {
                        // Persist state transitions (for example AUTHORIZED -> EXPIRED) even when authorization fails.
                        Consent saved = consentStore.save(consent);
                        if (previousStatus != saved.getStatus() && saved.getStatus() == ConsentStatus.EXPIRED) {
                            publish(saved, ConsentEventType.EXPIRED, Instant.now(clock));
                        }
                        throw exception;
                    }
                });
    }

    @Override
    public Optional<Consent> revokeConsent(String consentId, String reason) {
        return consentStore.findById(consentId)
                .map(consent -> {
                    ConsentStatus previousStatus = consent.getStatus();
                    consent.revoke(reason, Instant.now(clock));
                    Consent saved = consentStore.save(consent);
                    if (previousStatus != saved.getStatus()) {
                        publish(saved, ConsentEventType.REVOKED, saved.getRevokedAt());
                    }
                    return saved;
                });
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean hasActiveConsentForScopes(String consentId, Set<String> requiredScopes) {
        if (consentId == null || consentId.isBlank()) {
            return false;
        }
        return consentStore.findById(consentId)
                .map(this::refreshExpiryState)
                .filter(consent -> consent.getStatus() == ConsentStatus.AUTHORIZED)
                .map(consent -> consent.coversScopes(requiredScopes))
                .orElse(false);
    }

    /**
     * A consent past its expiry becomes EXPIRED when it is read. If the expiry sweep
     * holds or has already changed the row, the write fails on the optimistic lock;
     * the sweep has expired it (and recorded the event), so the committed row is
     * re-read and returned instead of answering 409. Another writer may have won
     * instead, leaving the row AUTHORIZED past its expiry: the re-read row gets the
     * same expiry check in memory, without a write, because the sweep owns the
     * EXPIRED event.
     */
    private Consent refreshExpiryState(Consent consent) {
        return refreshExpiryState(consent, true);
    }

    private Consent refreshExpiryState(Consent consent, boolean persistExpiry) {
        Instant now = Instant.now(clock);
        ConsentStatus previousStatus = consent.getStatus();
        consent.isActive(now);
        if (previousStatus == consent.getStatus() || !persistExpiry) {
            return consent;
        }
        try {
            return expiry.expire(consent);
        } catch (OptimisticLockingFailureException concurrentUpdate) {
            Consent committed = consentStore.findById(consent.getConsentId()).orElseThrow(() -> concurrentUpdate);
            committed.isActive(now);
            return committed;
        }
    }

    private void publish(Consent consent, ConsentEventType eventType, Instant occurredAt) {
        consentEventPort.publish(ConsentLifecycleEvent.from(consent, eventType, occurredAt));
    }
}
