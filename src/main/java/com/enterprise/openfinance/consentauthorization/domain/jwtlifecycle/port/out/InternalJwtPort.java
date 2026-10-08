package com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.port.out;

import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenIssueResult;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenPrincipal;

import java.time.Instant;

public interface InternalJwtPort {

    InternalTokenIssueResult issueToken(String subject, Instant issuedAt);

    InternalTokenPrincipal verify(String token, Instant now);
}

