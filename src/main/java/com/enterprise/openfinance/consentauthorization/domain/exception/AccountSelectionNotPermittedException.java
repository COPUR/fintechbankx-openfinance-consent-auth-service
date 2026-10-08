package com.enterprise.openfinance.consentauthorization.domain.exception;

/**
 * The PSU's account selection may not be bound to the consent: an account is not
 * held by the customer, or the channel may not select accounts while ownership
 * is not checked against the account directory. The web adapter maps it to 403.
 */
public class AccountSelectionNotPermittedException extends RuntimeException {

    public AccountSelectionNotPermittedException(String message) {
        super(message);
    }
}
