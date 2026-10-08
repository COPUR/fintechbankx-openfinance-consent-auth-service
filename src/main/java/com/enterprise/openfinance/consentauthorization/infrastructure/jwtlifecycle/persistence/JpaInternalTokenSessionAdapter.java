package com.enterprise.openfinance.consentauthorization.infrastructure.jwtlifecycle.persistence;

import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenSession;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.port.out.InternalTokenSessionPort;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import java.time.Instant;

@Repository
@ConditionalOnProperty(
        name = "openfinance.internal.tokens.storage",
        havingValue = "database",
        matchIfMissing = true)
public class JpaInternalTokenSessionAdapter implements InternalTokenSessionPort {

    private final InternalTokenSessionJpaRepository repository;

    public JpaInternalTokenSessionAdapter(InternalTokenSessionJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public void deactivateAllForSubject(String subject, Instant revokedAt) {
        repository.deactivateAllForSubject(subject, revokedAt);
    }

    @Override
    public void save(InternalTokenSession session) {
        InternalTokenSessionJpaEntity entity = repository.findById(session.getJti())
                .orElseGet(() -> InternalTokenSessionJpaEntity.fromDomain(session));
        entity.merge(session);
        repository.save(entity);
    }

    @Override
    public boolean isActive(String jti, Instant now) {
        return repository.existsByJtiAndActiveTrueAndExpiresAtAfter(jti, now);
    }

    @Override
    public void deactivate(String jti, Instant revokedAt) {
        repository.deactivate(jti, revokedAt);
    }
}
