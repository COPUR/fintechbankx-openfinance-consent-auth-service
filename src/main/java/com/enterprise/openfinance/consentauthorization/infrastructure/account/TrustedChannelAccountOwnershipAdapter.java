package com.enterprise.openfinance.consentauthorization.infrastructure.account;

import com.enterprise.openfinance.consentauthorization.domain.port.out.AccountOwnershipPort;

/**
 * INTERIM (openfinance.consent.account-ownership.mode=trusted-channel): there is
 * no account directory service yet, so the selection is accepted as made by the
 * PSU in the bank's authenticated first-party channel, the only party that can
 * authorize a consent. The channel lists only the PSU's own accounts, and the
 * data services check ownership again on every read. Recorded as an open risk in
 * README and docs/architecture/DEPLOYMENT_AND_WELL_ARCHITECTED.md; switch to
 * mode=directory once the directory exists.
 */
public class TrustedChannelAccountOwnershipAdapter implements AccountOwnershipPort {

    @Override
    public boolean isOwnedBy(String customerId, String accountId) {
        return customerId != null && !customerId.isBlank() && accountId != null && !accountId.isBlank();
    }
}
