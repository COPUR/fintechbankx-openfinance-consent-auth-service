package com.enterprise.openfinance.consentauthorization.domain.exception;

/**
 * Account ownership could not be established (directory unreachable, timed out or
 * answered unexpectedly). Authorization fails closed; the web adapter maps it to 503.
 */
public class AccountDirectoryUnavailableException extends RuntimeException {

    public AccountDirectoryUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    public AccountDirectoryUnavailableException(String message) {
        super(message);
    }
}
