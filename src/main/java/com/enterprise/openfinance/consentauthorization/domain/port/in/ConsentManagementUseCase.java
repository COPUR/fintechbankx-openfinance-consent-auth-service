package com.enterprise.openfinance.consentauthorization.domain.port.in;

import com.enterprise.openfinance.consentauthorization.domain.command.AuthorizeConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface ConsentManagementUseCase {

    Consent createConsent(CreateConsentCommand command);

    Optional<Consent> getConsent(String consentId);

    List<Consent> listConsentsByCustomer(String customerId);

    /**
     * The PSU authorizes the consent with their account selection and their
     * full-balances decision (false = balances masked). Throws
     * IllegalArgumentException for an invalid selection or for full balances
     * without the ReadBalances scope, IllegalStateException when an authorized
     * consent's accounts or full-balances grant would change,
     * AccountSelectionNotPermittedException when an account is not the PSU's (or the
     * channel may not select accounts) and AccountDirectoryUnavailableException when
     * ownership cannot be established (fail closed).
     */
    Optional<Consent> authorizeConsent(AuthorizeConsentCommand command);

    Optional<Consent> revokeConsent(String consentId, String reason);

    boolean hasActiveConsentForScopes(String consentId, Set<String> requiredScopes);
}
