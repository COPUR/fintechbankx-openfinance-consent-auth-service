package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentParty;
import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentManagementUseCase;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.ConsentResponse;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.CreateConsentRequest;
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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * TPP-facing consent API (/open-finance/v1, DPoP-bound tokens only). The caller
 * is always taken from the validated access token ({@link ConsentCallerResolver});
 * ids in the body or path are checked against it ({@link ConsentOwnerOperations}).
 */
@RestController
@Validated
@RequestMapping("/open-finance/v1/consents")
public class ConsentManagementController {

    private final ConsentManagementUseCase consentManagementUseCase;
    private final ConsentCallerResolver callerResolver;
    private final ConsentOwnerOperations operations;
    private final Clock clock;

    public ConsentManagementController(ConsentManagementUseCase consentManagementUseCase,
                                       ConsentCallerResolver callerResolver,
                                       ConsentOwnerOperations operations,
                                       Clock clock) {
        this.consentManagementUseCase = consentManagementUseCase;
        this.callerResolver = callerResolver;
        this.operations = operations;
        this.clock = clock;
    }

    @PostMapping
    public ResponseEntity<ConsentResponse> createConsent(
            @RequestHeader("Authorization") @NotBlank String authorization,
            @RequestHeader(value = "DPoP", required = false) String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") @NotBlank String interactionId,
            @RequestBody @Valid CreateConsentRequest request) {
        validateSecurityHeaders(authorization, interactionId);
        ConsentParty caller = callerResolver.currentParty();
        if (!caller.mayCreateFor(request.participantId(), request.customerId())) {
            throw new ConsentAccessDeniedException("participantId must be the calling client");
        }

        CreateConsentCommand command = new CreateConsentCommand(
                request.customerId(),
                request.participantId(),
                normalizeScopes(request.scopes()),
                request.accountIds(),
                request.purpose(),
                request.expiresAt(),
                request.vrpControlParameters() == null ? null : request.vrpControlParameters().toDomain(),
                request.bulkFileDeclaration() == null ? null : request.bulkFileDeclaration().toDomain()
        );

        Consent consent = consentManagementUseCase.createConsent(command);
        ConsentResponse response = ConsentResponse.from(consent, now());
        return ResponseEntity.created(URI.create("/open-finance/v1/consents/" + response.consentId()))
                .body(response);
    }

    @GetMapping("/{consentId}")
    public ResponseEntity<ConsentResponse> getConsent(
            @RequestHeader("Authorization") @NotBlank String authorization,
            @RequestHeader(value = "DPoP", required = false) String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") @NotBlank String interactionId,
            @PathVariable @NotBlank String consentId) {
        validateSecurityHeaders(authorization, interactionId);
        return operations.get(callerResolver.currentParty(), consentId);
    }

    @GetMapping
    public ResponseEntity<List<ConsentResponse>> listConsentsByCustomer(
            @RequestHeader("Authorization") @NotBlank String authorization,
            @RequestHeader(value = "DPoP", required = false) String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") @NotBlank String interactionId,
            @RequestParam("customerId") @NotBlank String customerId) {
        validateSecurityHeaders(authorization, interactionId);
        return ResponseEntity.ok(operations.listByCustomer(callerResolver.currentParty(), customerId));
    }

    /**
     * Kept for the published contract: a TPP never authorizes a consent (403 for its
     * own consent, 404 otherwise). The customer authorizes in the bank's channel. No
     * request body is read, so a TPP can never select accounts or allow full balances.
     */
    @PostMapping("/{consentId}/authorize")
    public ResponseEntity<ConsentResponse> authorizeConsent(
            @RequestHeader("Authorization") @NotBlank String authorization,
            @RequestHeader(value = "DPoP", required = false) String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") @NotBlank String interactionId,
            @PathVariable @NotBlank String consentId) {
        validateSecurityHeaders(authorization, interactionId);
        return operations.authorize(callerResolver.currentParty(), consentId, Set.of(), false);
    }

    @PatchMapping("/{consentId}/revoke")
    public ResponseEntity<ConsentResponse> revokeConsent(
            @RequestHeader("Authorization") @NotBlank String authorization,
            @RequestHeader(value = "DPoP", required = false) String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") @NotBlank String interactionId,
            @PathVariable @NotBlank String consentId,
            @RequestBody @Valid RevokeConsentRequest request) {
        validateSecurityHeaders(authorization, interactionId);
        return operations.revoke(callerResolver.currentParty(), consentId, request.reason());
    }

    private static void validateSecurityHeaders(String authorization, String interactionId) {
        String scheme = authorization.trim();
        if (!scheme.regionMatches(true, 0, "DPoP ", 0, 5)) {
            throw new IllegalArgumentException("Authorization header must use the DPoP token type");
        }
        if (interactionId.isBlank()) {
            throw new IllegalArgumentException("X-FAPI-Interaction-ID header is required");
        }
    }

    private static Set<String> normalizeScopes(Set<String> scopes) {
        return scopes.stream()
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(String::toUpperCase)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private Instant now() {
        return Instant.now(clock);
    }
}
