package com.enterprise.openfinance.consentauthorization.infrastructure.persistence;

import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
@ConditionalOnProperty(
        prefix = "openfinance.consent.persistence",
        name = "mode",
        havingValue = "database",
        matchIfMissing = true)
public class JpaConsentStore implements ConsentStore {

    private static final int DEFAULT_BOUNDED_LIMIT = 50;

    private final ConsentJpaRepository repository;

    public JpaConsentStore(ConsentJpaRepository repository) {
        this.repository = repository;
    }

    /** No consent id in the message: exception messages are not masked like logs are. */
    private static ObjectOptimisticLockingFailureException concurrentUpdate() {
        return new ObjectOptimisticLockingFailureException("consent was changed concurrently", null);
    }

    /**
     * Saves and flushes, so the returned consent carries the version the row has
     * after this change (the event's aggregateVersion). A consent loaded at an
     * older version than the row is rejected instead of overwriting newer state.
     */
    @Override
    public Consent save(Consent consent) {
        ConsentJpaEntity entity = repository.findById(consent.getConsentId())
                .map(existing -> {
                    if (existing.getVersion() != consent.getVersion()) {
                        throw concurrentUpdate();
                    }
                    existing.merge(consent);
                    return existing;
                })
                .orElseGet(() -> ConsentJpaEntity.fromDomain(consent));
        try {
            return repository.saveAndFlush(entity).toDomain();
        } catch (OptimisticLockingFailureException e) {
            throw concurrentUpdate(); // Hibernate's message names the entity id
        }
    }

    @Override
    public Optional<Consent> findById(String consentId) {
        return repository.findById(consentId).map(ConsentJpaEntity::toDomain);
    }

    @Override
    public List<Consent> lockDueForExpiry(Instant now, int limit) {
        repository.limitLockWaitInThisTransaction();
        return repository.lockDueForExpiry(now, limit).stream()
                .map(ConsentJpaEntity::toDomain)
                .toList();
    }

    @Override
    public List<Consent> findByCustomerId(String customerId) {
        return findByCustomerId(customerId, DEFAULT_BOUNDED_LIMIT);
    }

    @Override
    public List<Consent> findByCustomerId(String customerId, int limit) {
        int boundedLimit = Math.max(1, limit);
        return repository.findByCustomerIdOrderByCreatedAtDesc(customerId, PageRequest.of(0, boundedLimit)).stream()
                .map(ConsentJpaEntity::toDomain)
                .toList();
    }
}
