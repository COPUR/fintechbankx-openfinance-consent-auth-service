package com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.port.out;

import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalSystemSecretRecord;

import java.util.Optional;

public interface InternalSystemSecretPort {

    Optional<InternalSystemSecretRecord> findBySecretKey(String secretKey);

    InternalSystemSecretRecord save(InternalSystemSecretRecord record);
}
