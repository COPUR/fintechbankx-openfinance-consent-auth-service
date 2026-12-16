package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.Set;

/**
 * The PSU's account selection and balance decision when authorizing a consent in the
 * first-party channel. Only this channel accepts it; the TPP API never does.
 *
 * @param accountIds   internal account ids (never raw account numbers) the consent will
 *                     cover; must be held by the customer, must be among the TPP's
 *                     requested accounts when it requested any, and is required for
 *                     account-reading scopes. Omitted or empty = no account access.
 * @param fullBalances true only when the customer explicitly allows full balance
 *                     amounts; needs the ReadBalances scope. Omitted, null or false =
 *                     balances are masked.
 */
public record AuthorizeConsentRequest(@Size(max = 100) Set<@NotBlank @Size(max = 64) String> accountIds,
                                      Boolean fullBalances) {

    /** Selection without the full-balances grant (balances masked). */
    public AuthorizeConsentRequest(Set<String> accountIds) {
        this(accountIds, null);
    }

    /** Fail closed: anything but an explicit true means masked. */
    public boolean fullBalancesRequested() {
        return Boolean.TRUE.equals(fullBalances);
    }
}
