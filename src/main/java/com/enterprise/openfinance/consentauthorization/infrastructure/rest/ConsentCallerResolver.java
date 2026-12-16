package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

import com.enterprise.openfinance.consentauthorization.domain.model.ConsentParty;
import com.enterprise.openfinance.consentauthorization.infrastructure.security.ConsentCallerProperties;
import com.enterprise.openfinance.consentauthorization.infrastructure.security.OidcProperties;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Derives the caller of a consent operation from the validated access token:
 * <ul>
 *   <li>realm role "service": an internal service (client id from azp);</li>
 *   <li>azp on openfinance.consent.first-party-clients: the PSU in the bank's own
 *       channel, identified by the configured customer-id claim (required);</li>
 *   <li>any other client: a TPP (participant = azp). A customer-id claim on a TPP
 *       token only limits whom the TPP may create consents for.</li>
 * </ul>
 */
@Component
public class ConsentCallerResolver {

    private final String psuIdClaim;
    private final ConsentCallerProperties callers;

    public ConsentCallerResolver(OidcProperties oidcProperties, ConsentCallerProperties callers) {
        this.psuIdClaim = oidcProperties.psuIdClaim();
        this.callers = callers;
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
        String customerId = jwt.getClaimAsString(psuIdClaim);
        try {
            if (internalService) {
                return ConsentParty.internalService(firstNonBlank(clientId, jwt.getSubject()));
            }
            if (callers.isFirstPartyClient(clientId)) {
                return ConsentParty.customer(clientId, customerId);
            }
            return ConsentParty.thirdPartyForCustomer(clientId, customerId);
        } catch (IllegalArgumentException e) {
            throw new AuthenticationCredentialsNotFoundException("the access token identifies no client or customer");
        }
    }

    private static String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : second;
    }
}
