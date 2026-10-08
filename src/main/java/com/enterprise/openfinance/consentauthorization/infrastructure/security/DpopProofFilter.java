package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Enforces sender-constrained access tokens for TPP callers on the consent API:
 * the token must be presented with the DPoP scheme, carry cnf.jkt and come with a
 * valid proof for this request. Runs after bearer-token authentication; not a
 * Spring bean so that it only joins the consent API filter chain.
 */
public class DpopProofFilter extends OncePerRequestFilter {

    private final DpopProofValidator validator;
    private final Set<String> exemptAuthorities;
    private final Set<String> exemptClients;
    private final ObjectMapper objectMapper;

    public DpopProofFilter(DpopProofValidator validator, DpopProperties properties, ObjectMapper objectMapper) {
        this.validator = validator;
        this.exemptAuthorities = properties.exemptRoles().stream()
                .map(role -> "ROLE_" + role.trim().toUpperCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        this.exemptClients = Set.copyOf(properties.exemptClients());
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication) || isExempt(jwtAuthentication)) {
            chain.doFilter(request, response);
            return;
        }
        Jwt token = jwtAuthentication.getToken();
        try {
            if (!DpopAwareBearerTokenResolver.usesDpopScheme(request)) {
                throw new DpopValidationException("TPP access tokens must be presented with the DPoP authorization scheme");
            }
            List<String> proofs = Collections.list(request.getHeaders("DPoP"));
            if (proofs.size() != 1 || proofs.getFirst().isBlank()) {
                throw new DpopValidationException("exactly one DPoP proof header is required");
            }
            validator.validate(proofs.getFirst(), request.getMethod(), request.getRequestURL().toString(),
                    token.getTokenValue(), boundKeyThumbprint(token));
        } catch (DpopValidationException e) {
            reject(request, response, e.getMessage());
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean isExempt(JwtAuthenticationToken authentication) {
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if (exemptAuthorities.contains(authority.getAuthority())) {
                return true;
            }
        }
        String clientId = authentication.getToken().getClaimAsString("azp");
        return clientId != null && exemptClients.contains(clientId);
    }

    private static String boundKeyThumbprint(Jwt token) {
        Map<String, Object> cnf = token.getClaimAsMap("cnf");
        Object jkt = cnf == null ? null : cnf.get("jkt");
        if (!(jkt instanceof String value) || value.isBlank()) {
            throw new DpopValidationException("access token is not DPoP-bound (cnf.jkt missing)");
        }
        return value;
    }

    private void reject(HttpServletRequest request, HttpServletResponse response, String reason) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate",
                "DPoP error=\"invalid_dpop_proof\", algs=\"ES256 PS256 RS256\"");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(),
                ErrorResponse.of("INVALID_DPOP_PROOF", reason, request.getHeader("X-FAPI-Interaction-ID")));
    }
}
