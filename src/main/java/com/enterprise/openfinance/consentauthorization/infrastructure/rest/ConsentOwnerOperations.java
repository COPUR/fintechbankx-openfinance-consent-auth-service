package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

import com.enterprise.openfinance.consentauthorization.domain.command.AuthorizeConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentParty;
import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentManagementUseCase;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.ConsentResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Ownership-checked consent reads and transitions shared by the TPP API
 * (/open-finance/v1, DPoP) and the first-party API (/api/v1, Bearer). A consent
 * the caller may not see is 404 with the same constant body as an unknown id
 * (ConsentNotFoundException), so ids cannot be probed; a visible consent the
 * caller may not change is 403.
 */
@Component
class ConsentOwnerOperations {

    private final ConsentManagementUseCase consents;
    private final Clock clock;

    ConsentOwnerOperations(ConsentManagementUseCase consents, Clock clock) {
        this.consents = consents;
        this.clock = clock;
    }

    ResponseEntity<ConsentResponse> get(ConsentParty caller, String consentId) {
        return consents.getConsent(consentId)
                .filter(consent -> consent.isVisibleTo(caller))
                .map(consent -> ResponseEntity.ok(ConsentResponse.from(consent, now())))
                .orElseThrow(ConsentNotFoundException::new);
    }

    List<ConsentResponse> listByCustomer(ConsentParty caller, String customerId) {
        boolean everyConsentOfCustomer = caller.mayListConsentsOf(customerId);
        return consents.listConsentsByCustomer(customerId).stream()
                .filter(consent -> everyConsentOfCustomer || consent.isVisibleTo(caller))
                .map(consent -> ConsentResponse.from(consent, now()))
                .toList();
    }

    ResponseEntity<ConsentResponse> authorize(ConsentParty caller, String consentId, Set<String> selectedAccountIds,
                                              boolean fullBalances) {
        Consent current = visible(consentId, caller);
        if (!current.isAuthorizableBy(caller)) {
            throw new ConsentAccessDeniedException(
                    "only the customer who owns the consent can authorize it, in the bank's own channel");
        }
        return consents.authorizeConsent(new AuthorizeConsentCommand(consentId, selectedAccountIds, fullBalances))
                .map(consent -> ResponseEntity.ok(ConsentResponse.from(consent, now())))
                .orElseThrow(ConsentNotFoundException::new);
    }

    ResponseEntity<ConsentResponse> revoke(ConsentParty caller, String consentId, String reason) {
        Consent current = visible(consentId, caller);
        if (!current.isRevocableBy(caller)) {
            throw new ConsentAccessDeniedException("only the owning participant or customer can revoke the consent");
        }
        return consents.revokeConsent(consentId, reason)
                .map(consent -> ResponseEntity.ok(ConsentResponse.from(consent, now())))
                .orElseThrow(ConsentNotFoundException::new);
    }

    private Consent visible(String consentId, ConsentParty caller) {
        return consents.getConsent(consentId).filter(consent -> consent.isVisibleTo(caller))
                .orElseThrow(ConsentNotFoundException::new);
    }

    private Instant now() {
        return Instant.now(clock);
    }
}
