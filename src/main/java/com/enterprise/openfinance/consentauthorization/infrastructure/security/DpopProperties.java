package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;
import java.util.Locale;

/**
 * RFC 9449 proof-of-possession. DPoP applies by path: every request under
 * /open-finance/** must present a DPoP-bound token with a valid proof, whoever the
 * caller is; internal services and first-party channels use /api/v1/** with Bearer.
 *
 * <p>{@code publicBaseUrl} is the external origin TPPs call (the API gateway). The
 * expected proof htu is this base URL plus the request path; Host and X-Forwarded-*
 * headers are client-controlled and never used for it.
 */
@ConfigurationProperties(prefix = "openfinance.security.dpop")
public record DpopProperties(
        boolean enabled,
        Duration proofMaxAge,
        Duration clockSkew,
        String replayStore,
        String publicBaseUrl) {

    static final String DEFAULT_PUBLIC_BASE_URL = "http://localhost:8080";

    public DpopProperties {
        proofMaxAge = proofMaxAge == null ? Duration.ofSeconds(60) : proofMaxAge;
        clockSkew = clockSkew == null ? Duration.ofSeconds(5) : clockSkew;
        replayStore = replayStore == null ? "database" : replayStore;
        // Unset: local default. Set but blank (an unfilled Helm value): refuse to start.
        publicBaseUrl = validBaseUrl(publicBaseUrl == null ? DEFAULT_PUBLIC_BASE_URL : publicBaseUrl.strip());
    }

    /** The htu a proof for this request path must carry. */
    public String expectedHtu(String requestPath) {
        return publicBaseUrl + requestPath;
    }

    private static String validBaseUrl(String value) {
        if (value.isEmpty()) {
            throw new IllegalArgumentException("openfinance.security.dpop.public-base-url (DPOP_PUBLIC_BASE_URL) must be set");
        }
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("openfinance.security.dpop.public-base-url is not a valid URL", e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!("https".equals(scheme) || "http".equals(scheme)) || uri.getHost() == null
                || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException(
                    "openfinance.security.dpop.public-base-url must be an absolute http(s) URL without query or fragment");
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
