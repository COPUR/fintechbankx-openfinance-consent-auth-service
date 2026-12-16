package com.enterprise.openfinance.consentauthorization.domain.port.out;

import com.enterprise.openfinance.consentauthorization.domain.model.Consent;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ConsentStore {

    Consent save(Consent consent);

    Optional<Consent> findById(String consentId);

    List<Consent> findByCustomerId(String customerId);

    /**
     * Up to {@code limit} consents belonging to {@code customerId}, newest first.
     */
    default List<Consent> findByCustomerId(String customerId, int limit) {
        int effectiveLimit = Math.max(1, limit);
        List<Consent> all = findByCustomerId(customerId);
        return all.size() <= effectiveLimit ? all : all.subList(0, effectiveLimit);
    }

    /**
     * Up to {@code limit} PENDING or AUTHORIZED consents with expiresAt at or before
     * {@code now}, oldest expiry first, locked for the caller's transaction. Rows another
     * replica has locked are skipped, not waited for, so concurrent sweeps never take
     * the same consent.
     */
    List<Consent> lockDueForExpiry(Instant now, int limit);
}
