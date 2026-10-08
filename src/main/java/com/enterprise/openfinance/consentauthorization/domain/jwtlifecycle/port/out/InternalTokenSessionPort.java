package com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.port.out;

import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenSession;

import java.time.Instant;

public interface InternalTokenSessionPort {

    void deactivateAllForSubject(String subject, Instant revokedAt);

    void save(InternalTokenSession session);

    boolean isActive(String jti, Instant now);

    void deactivate(String jti, Instant revokedAt);
}

