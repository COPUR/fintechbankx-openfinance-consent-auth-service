package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentEventPort;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Used only when openfinance.outbox.enabled=false (isolated web tests, local experiments). */
@Component
@ConditionalOnProperty(prefix = "openfinance.outbox", name = "enabled", havingValue = "false")
public class NoOpConsentEventAdapter implements ConsentEventPort {

    @Override
    public void publish(ConsentLifecycleEvent event) {
        // intentionally empty
    }
}
