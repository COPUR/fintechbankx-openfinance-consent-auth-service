package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

/**
 * What a payment service needs to decide whether it may act under a consent.
 * No purpose, timestamps or revocation text. {@code usable} is true only for an
 * AUTHORIZED consent that has not expired. {@code fullBalancesGranted} is true only
 * when the customer explicitly allowed full balance amounts; false = masked.
 * {@code vrpControlParameters} and {@code bulkFileDeclaration} are the payment controls the
 * customer authorised, as the TPP declared them; each key is absent when none was declared.
 */
public record ConsentServiceView(
        String consentId,
        String participantId,
        String customerId,
        List<String> scopes,
        List<String> accountIds,
        boolean fullBalancesGranted,
        @JsonInclude(JsonInclude.Include.NON_NULL) VrpControlParametersView vrpControlParameters,
        @JsonInclude(JsonInclude.Include.NON_NULL) BulkFileDeclarationView bulkFileDeclaration,
        ConsentStatus status,
        Instant expiresAt,
        boolean usable
) {
    public static ConsentServiceView from(Consent consent, Instant now) {
        boolean usable = consent.isActive(now); // also moves a lapsed consent to EXPIRED
        return new ConsentServiceView(
                consent.getConsentId(),
                consent.getParticipantId(),
                consent.getCustomerId(),
                consent.getScopes().stream().sorted().toList(),
                consent.getAccountIds().stream().sorted().toList(),
                consent.isFullBalancesGranted(),
                VrpControlParametersView.from(consent.getVrpControlParameters().orElse(null)),
                BulkFileDeclarationView.from(consent.getBulkFileDeclaration().orElse(null)),
                consent.getStatus(),
                consent.getExpiresAt(),
                usable);
    }
}
