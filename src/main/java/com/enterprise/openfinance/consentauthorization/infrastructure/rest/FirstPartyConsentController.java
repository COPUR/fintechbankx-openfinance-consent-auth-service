package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.AuthorizeConsentRequest;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.ConsentResponse;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.RevokeConsentRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

/**
 * Consent operations for FinTechBankX's own channels acting for a signed-in
 * customer (Bearer, azp on openfinance.consent.first-party-clients). The customer
 * comes from the token, so a customer sees, authorizes and revokes only their own
 * consents. GET /api/v1/consents/{id} is the service view
 * ({@link ConsentServiceViewController}).
 */
@RestController
@Validated
@RequestMapping("/api/v1/consents")
public class FirstPartyConsentController {

    private final ConsentOwnerOperations operations;
    private final ConsentCallerResolver callerResolver;

    public FirstPartyConsentController(ConsentOwnerOperations operations, ConsentCallerResolver callerResolver) {
        this.operations = operations;
        this.callerResolver = callerResolver;
    }

    @GetMapping
    public ResponseEntity<List<ConsentResponse>> listConsentsByCustomer(@RequestParam("customerId") @NotBlank String customerId) {
        return ResponseEntity.ok(operations.listByCustomer(callerResolver.currentParty(), customerId));
    }

    /**
     * The customer authorizes the consent, selects the accounts it covers (body
     * optional only for consents without account access) and may allow full balance
     * amounts (fullBalances; absent = masked).
     */
    @PostMapping("/{consentId}/authorize")
    public ResponseEntity<ConsentResponse> authorizeConsent(@PathVariable @NotBlank String consentId,
                                                            @RequestBody(required = false) @Valid AuthorizeConsentRequest request) {
        Set<String> selection = request == null || request.accountIds() == null ? Set.of() : request.accountIds();
        boolean fullBalances = request != null && request.fullBalancesRequested();
        return operations.authorize(callerResolver.currentParty(), consentId, selection, fullBalances);
    }

    @PatchMapping("/{consentId}/revoke")
    public ResponseEntity<ConsentResponse> revokeConsent(@PathVariable @NotBlank String consentId,
                                                         @RequestBody @Valid RevokeConsentRequest request) {
        return operations.revoke(callerResolver.currentParty(), consentId, request.reason());
    }
}
