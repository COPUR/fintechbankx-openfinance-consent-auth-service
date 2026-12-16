package com.enterprise.openfinance.consentauthorization.domain.port.out;

import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;

/**
 * Records a consent fact for publication. Implementations must write in the
 * caller's transaction (transactional outbox), never straight to a broker.
 */
public interface ConsentEventPort {

    void publish(ConsentLifecycleEvent event);
}
