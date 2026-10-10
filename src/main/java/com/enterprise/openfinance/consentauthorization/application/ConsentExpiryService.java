package com.enterprise.openfinance.consentauthorization.application;

import com.enterprise.openfinance.consentauthorization.domain.event.ConsentEventType;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentExpiryUseCase;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentEventPort;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;

/**
 * One page of the expiry sweep: lock the due consents (skipping rows another replica
 * holds), move each to EXPIRED and record its EXPIRED event in the same transaction,
 * so the state change and the outbox row commit together.
 */
@Service
public class ConsentExpiryService implements ConsentExpiryUseCase {

    private final ConsentStore consentStore;
    private final ConsentEventPort consentEventPort;
    private final Clock clock;

    public ConsentExpiryService(ConsentStore consentStore, ConsentEventPort consentEventPort, Clock clock) {
        this.consentStore = consentStore;
        this.consentEventPort = consentEventPort;
        this.clock = clock;
    }

    @Override
    @Transactional
    public int expireDueConsents(int pageSize) {
        Instant now = Instant.now(clock);
        int expired = 0;
        for (Consent consent : consentStore.lockDueForExpiry(now, pageSize)) {
            if (consent.expireIfDue(now)) {
                Consent saved = consentStore.save(consent);
                consentEventPort.publish(ConsentLifecycleEvent.from(saved, ConsentEventType.EXPIRED, now));
                expired++;
            }
        }
        return expired;
    }

    /**
     * Expires one consent a read found past its expiry, with its EXPIRED event, in a
     * transaction of its own: if the sweep holds or has already changed the row, the
     * optimistic-lock failure rolls back only this write, and the caller can re-read.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Consent expire(Consent consent) {
        Instant now = Instant.now(clock);
        Consent saved = consentStore.save(consent);
        consentEventPort.publish(ConsentLifecycleEvent.from(saved, ConsentEventType.EXPIRED, now));
        return saved;
    }
}
