package com.enterprise.openfinance.consentauthorization.domain.command;

import java.util.Set;

/**
 * The PSU authorizes a consent in the first-party channel, selects the accounts
 * it covers and decides whether balances may be shown in full.
 *
 * @param selectedAccountIds internal account ids the PSU selected; empty = no
 *                           account access (allowed only when the consent has no
 *                           account-reading scope and the TPP requested no accounts)
 * @param fullBalances       true only when the PSU explicitly allowed full balance
 *                           amounts (needs the ReadBalances scope); false = masked
 */
public record AuthorizeConsentCommand(String consentId, Set<String> selectedAccountIds, boolean fullBalances) {

    public AuthorizeConsentCommand {
        if (consentId == null || consentId.isBlank()) {
            throw new IllegalArgumentException("consentId is required");
        }
        if (selectedAccountIds == null) {
            selectedAccountIds = Set.of();
        } else {
            for (String accountId : selectedAccountIds) {
                if (accountId == null) {
                    throw new IllegalArgumentException("accountId cannot be blank");
                }
            }
            selectedAccountIds = Set.copyOf(selectedAccountIds);
        }
    }

    /** Authorization without the full-balances grant: balances stay masked. */
    public AuthorizeConsentCommand(String consentId, Set<String> selectedAccountIds) {
        this(consentId, selectedAccountIds, false);
    }

    /** Authorization of a consent without account access. */
    public static AuthorizeConsentCommand withoutAccounts(String consentId) {
        return new AuthorizeConsentCommand(consentId, Set.of());
    }
}
