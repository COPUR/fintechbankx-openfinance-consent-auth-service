package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentManagementUseCase;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.ConsentServiceView;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;

/**
 * GET /api/v1/consents/{id}: consent check for internal payment services
 * (client-credentials Bearer token, realm role "service", azp on
 * openfinance.consent.service-callers; enforced by ConsentApiSecurityConfiguration).
 * Not offered under /open-finance/v1, which is TPP-only.
 */
@RestController
@Validated
@RequestMapping("/api/v1/consents")
public class ConsentServiceViewController {

    private final ConsentManagementUseCase consentManagementUseCase;
    private final Clock clock;

    public ConsentServiceViewController(ConsentManagementUseCase consentManagementUseCase, Clock clock) {
        this.consentManagementUseCase = consentManagementUseCase;
        this.clock = clock;
    }

    @GetMapping("/{consentId}")
    public ResponseEntity<ConsentServiceView> getConsent(@PathVariable @NotBlank String consentId) {
        Instant now = Instant.now(clock);
        return consentManagementUseCase.getConsent(consentId)
                .map(consent -> ResponseEntity.ok(ConsentServiceView.from(consent, now)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
