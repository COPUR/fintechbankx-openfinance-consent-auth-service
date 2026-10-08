package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * RFC 9449 proof-of-possession. DPoP applies by path: every request under
 * /open-finance/** must present a DPoP-bound token with a valid proof, whoever the
 * caller is; internal services and first-party channels use /api/v1/** with Bearer.
 */
@ConfigurationProperties(prefix = "openfinance.security.dpop")
public record DpopProperties(
        boolean enabled,
        Duration proofMaxAge,
        Duration clockSkew,
        String replayStore) {

    public DpopProperties {
        proofMaxAge = proofMaxAge == null ? Duration.ofSeconds(60) : proofMaxAge;
        clockSkew = clockSkew == null ? Duration.ofSeconds(5) : clockSkew;
        replayStore = replayStore == null ? "database" : replayStore;
    }
}
