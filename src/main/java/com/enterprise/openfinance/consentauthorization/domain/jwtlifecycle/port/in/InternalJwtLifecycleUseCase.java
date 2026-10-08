package com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.port.in;

import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.command.InternalAuthenticateCommand;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenIssueResult;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenPrincipal;

public interface InternalJwtLifecycleUseCase {

    InternalTokenIssueResult authenticate(InternalAuthenticateCommand command);

    InternalTokenPrincipal validateBearerToken(String authorizationHeader);

    void logout(String authorizationHeader);
}

