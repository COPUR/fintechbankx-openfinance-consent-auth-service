package com.enterprise.openfinance.consentauthorization.domain.exception;

/**
 * An OAuth 2.0 / PKCE request the authorization rules reject. {@code error} is the
 * RFC 6749 error code (invalid_grant, access_denied, ...); the web adapter maps it
 * to the HTTP status.
 */
public class OAuthProtocolException extends RuntimeException {

    private final String error;

    public OAuthProtocolException(String error, String message) {
        super(message);
        this.error = error;
    }

    public String getError() {
        return error;
    }
}
