package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Platform identity provider (Keycloak realm fintechbankx). Access tokens must be
 * issued by {@code issuerUri} and name {@code audience} (this service id) in aud.
 */
@ConfigurationProperties(prefix = "openfinance.security.oidc")
public record OidcProperties(String issuerUri, String jwkSetUri, String audience, String psuIdClaim) {

    public OidcProperties {
        audience = audience == null || audience.isBlank() ? "svc-of-consent-authorization" : audience;
        psuIdClaim = psuIdClaim == null || psuIdClaim.isBlank() ? "customer_id" : psuIdClaim;
    }
}
