package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * RFC 9449 proof-of-possession for TPP callers. Callers holding one of
 * {@code exemptRoles} (internal client-credentials, bound by mesh mTLS) or using
 * one of {@code exemptClients} (first-party channels) are not required to send proofs.
 */
@ConfigurationProperties(prefix = "openfinance.security.dpop")
public record DpopProperties(
        boolean enabled,
        Duration proofMaxAge,
        Duration clockSkew,
        String replayStore,
        List<String> exemptRoles,
        List<String> exemptClients) {

    public DpopProperties {
        proofMaxAge = proofMaxAge == null ? Duration.ofSeconds(60) : proofMaxAge;
        clockSkew = clockSkew == null ? Duration.ofSeconds(5) : clockSkew;
        replayStore = replayStore == null ? "database" : replayStore;
        exemptRoles = exemptRoles == null ? List.of() : List.copyOf(exemptRoles);
        exemptClients = exemptClients == null ? List.of() : List.copyOf(exemptClients);
    }
}
