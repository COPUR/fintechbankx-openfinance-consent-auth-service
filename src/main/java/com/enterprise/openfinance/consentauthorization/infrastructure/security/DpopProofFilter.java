package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Enforces sender-constrained access tokens on the TPP-facing path
 * (/open-finance/**): the token must be presented with the DPoP scheme, carry
 * cnf.jkt and come with a valid proof for this request. DPoP applies by path, not
 * by caller, so there are no role or client exemptions; /api/v1/** is not
 * filtered. Runs after bearer-token authentication; not a Spring bean so that it
 * only joins the consent API filter chain. The expected htu is the configured public
 * base URL plus the request path, never a URL rebuilt from Host or X-Forwarded-*;
 * both compare after RFC 9449 section 4.3 normalisation (DpopProofValidator.normalize).
 */
public class DpopProofFilter extends OncePerRequestFilter {

    private final DpopProofValidator validator;
    static final String DPOP_PATH_PREFIX = "/open-finance/";

    private final DpopProperties properties;
    private final ObjectMapper objectMapper;

    public DpopProofFilter(DpopProofValidator validator, DpopProperties properties, ObjectMapper objectMapper) {
        this.validator = validator;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /**
     * Decides on the decoded path, the one Spring MVC routes on: testing the raw URI
     * would let /open-financ%65/... reach the TPP controllers without a proof check.
     * A path that does not decode is filtered (fail closed).
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String raw = request.getRequestURI().substring(request.getContextPath().length());
        String path;
        try {
            path = URI.create("http://localhost" + raw).getPath();
        } catch (IllegalArgumentException e) {
            return false;
        }
        return path != null && !path.startsWith(DPOP_PATH_PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
            chain.doFilter(request, response);
            return;
        }
        Jwt token = jwtAuthentication.getToken();
        try {
            if (!DpopAwareBearerTokenResolver.usesDpopScheme(request)) {
                throw new DpopValidationException("access tokens on /open-finance must be presented with the DPoP authorization scheme");
            }
            List<String> proofs = Collections.list(request.getHeaders("DPoP"));
            if (proofs.size() != 1 || proofs.getFirst().isBlank()) {
                throw new DpopValidationException("exactly one DPoP proof header is required");
            }
            validator.validate(proofs.getFirst(), request.getMethod(), properties.expectedHtu(request.getRequestURI()),
                    token.getTokenValue(), boundKeyThumbprint(token));
        } catch (DpopValidationException e) {
            reject(request, response, e.getMessage());
            return;
        }
        chain.doFilter(request, response);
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
