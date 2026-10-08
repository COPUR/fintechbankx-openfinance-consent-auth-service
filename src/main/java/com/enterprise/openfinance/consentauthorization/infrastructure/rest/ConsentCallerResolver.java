package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

import com.enterprise.openfinance.consentauthorization.domain.model.ConsentParty;
import com.enterprise.openfinance.consentauthorization.infrastructure.security.OidcProperties;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Derives the caller of a consent operation from the validated access token:
 * TPP client id from azp (or client_id), the PSU's customer id from the
 * configured claim, internal services from the realm role "service".
 */
@Component
public class ConsentCallerResolver {

    private final String psuIdClaim;

    public ConsentCallerResolver(OidcProperties oidcProperties) {
        this.psuIdClaim = oidcProperties.psuIdClaim();
    }

    public ConsentParty currentParty() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
            throw new AuthenticationCredentialsNotFoundException("an authenticated caller is required");
        }
        Jwt jwt = jwtAuthentication.getToken();
        String clientId = firstNonBlank(jwt.getClaimAsString("azp"), jwt.getClaimAsString("client_id"));
        boolean internalService = jwtAuthentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_SERVICE".equals(authority.getAuthority()));
        try {
            if (internalService) {
                return ConsentParty.internalService(firstNonBlank(clientId, jwt.getSubject()));
            }
            return new ConsentParty(clientId, jwt.getClaimAsString(psuIdClaim), false);
        } catch (IllegalArgumentException e) {
            throw new AuthenticationCredentialsNotFoundException("the access token identifies no client or customer");
        }
    }

    private static String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : second;
    }
}
