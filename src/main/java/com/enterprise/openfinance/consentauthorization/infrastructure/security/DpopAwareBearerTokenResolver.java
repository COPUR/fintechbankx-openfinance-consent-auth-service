package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Reads the access token from {@code Authorization: DPoP <token>} (RFC 9449) or
 * {@code Authorization: Bearer <token>}. Whether the Bearer scheme is acceptable
 * for the caller is decided by {@link DpopProofFilter} after authentication.
 */
public class DpopAwareBearerTokenResolver implements BearerTokenResolver {

    private static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9\\-._~+/]+=*$");

    @Override
    public String resolve(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null) {
            return null;
        }
        String lower = header.toLowerCase(Locale.ROOT);
        String token;
        if (lower.startsWith("dpop ")) {
            token = header.substring(5).trim();
        } else if (lower.startsWith("bearer ")) {
            token = header.substring(7).trim();
        } else {
            return null;
        }
        return TOKEN.matcher(token).matches() ? token : null;
    }

    static boolean usesDpopScheme(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        return header != null && header.regionMatches(true, 0, "DPoP ", 0, 5);
    }
}
