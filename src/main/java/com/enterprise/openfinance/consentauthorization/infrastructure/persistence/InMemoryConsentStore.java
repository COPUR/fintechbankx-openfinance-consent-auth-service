package com.enterprise.openfinance.consentauthorization.infrastructure.persistence;

import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
@Profile({"local", "test"})
@ConditionalOnProperty(prefix = "openfinance.consent.persistence", name = "mode", havingValue = "inmemory")
public class InMemoryConsentStore implements ConsentStore {

    private final ConcurrentHashMap<String, Consent> store = new ConcurrentHashMap<>();

    @Override
    public Consent save(Consent consent) {
        store.put(consent.getConsentId(), consent);
        return consent;
    }

    @Override
    public Optional<Consent> findById(String consentId) {
        return Optional.ofNullable(store.get(consentId));
    }

    @Override
    public List<Consent> lockDueForExpiry(Instant now, int limit) {
        return store.values().stream()
                .filter(consent -> consent.getStatus() == ConsentStatus.PENDING
                        || consent.getStatus() == ConsentStatus.AUTHORIZED)
                .filter(consent -> consent.isExpired(now))
                .sorted(java.util.Comparator.comparing(Consent::getExpiresAt))
                .limit(limit)
                .toList();
    }

    @Override
    public List<Consent> findByCustomerId(String customerId) {
        return findByCustomerId(customerId, Integer.MAX_VALUE);
    }

    @Override
    public List<Consent> findByCustomerId(String customerId, int limit) {
        int boundedLimit = Math.max(1, limit);
        return store.values().stream()
                .filter(consent -> customerId.equals(consent.getCustomerId()))
                .sorted(Comparator.comparing(Consent::getCreatedAt).reversed())
                .limit(boundedLimit)
                .toList();
    }
}
