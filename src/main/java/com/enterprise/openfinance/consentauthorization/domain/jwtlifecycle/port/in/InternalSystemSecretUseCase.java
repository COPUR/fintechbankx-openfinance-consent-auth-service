package com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.port.in;

import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.command.UpsertInternalSystemSecretCommand;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalSystemSecretView;

import java.util.Optional;

public interface InternalSystemSecretUseCase {

    InternalSystemSecretView upsert(UpsertInternalSystemSecretCommand command);

    Optional<InternalSystemSecretView> getMetadata(String secretKey);
}
