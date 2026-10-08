package com.enterprise.openfinance.consentauthorization.domain.port.out;

/**
 * Answers whether a customer holds an account, so a consent is bound only to the
 * PSU's own accounts. Implementations fail closed: when the answer cannot be
 * obtained they throw
 * {@link com.enterprise.openfinance.consentauthorization.domain.exception.AccountDirectoryUnavailableException}
 * and never return true. Only the PSU in the first-party channel authorizes
 * (and so selects accounts), which the interim trusted-channel implementation
 * relies on.
 */
public interface AccountOwnershipPort {

    boolean isOwnedBy(String customerId, String accountId);
}
