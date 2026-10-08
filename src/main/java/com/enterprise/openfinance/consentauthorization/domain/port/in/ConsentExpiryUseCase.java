package com.enterprise.openfinance.consentauthorization.domain.port.in;

/**
 * Expires consents whose expiresAt has passed without waiting for a read, so the
 * EXPIRED fact reaches consumers on time (scheduled sweep).
 */
public interface ConsentExpiryUseCase {

    /**
     * Expires up to {@code pageSize} due consents in one transaction, each with its
     * EXPIRED outbox event, and returns how many it expired. A result below
     * {@code pageSize} means nothing more was due (or the rest is held by another replica).
     */
    int expireDueConsents(int pageSize);
}
