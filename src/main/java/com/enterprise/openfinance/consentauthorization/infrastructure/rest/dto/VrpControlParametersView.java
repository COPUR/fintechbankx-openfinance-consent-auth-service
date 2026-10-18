package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import com.enterprise.openfinance.consentauthorization.domain.model.VrpControlParameters;

import java.time.Instant;
import java.util.List;

/**
 * VRP control parameters as declared at creation, in the consent views. Amounts are
 * strings at the currency's minor units; limits in period-length order (Day first).
 */
public record VrpControlParametersView(
        String maximumIndividualAmount,
        String currency,
        List<PeriodicLimit> periodicLimits,
        Instant validFrom,
        Instant validTo
) {
    public record PeriodicLimit(String periodType, String periodAlignment, String amount) {
    }

    /** Null when the consent has none, so the views leave the key out. */
    public static VrpControlParametersView from(VrpControlParameters vrp) {
        if (vrp == null) {
            return null;
        }
        return new VrpControlParametersView(
                vrp.maximumIndividualAmount().toPlainString(),
                vrp.currency(),
                vrp.periodicLimits().stream()
                        .map(limit -> new PeriodicLimit(limit.periodType().code(), limit.periodAlignment().code(),
                                limit.amount().toPlainString()))
                        .toList(),
                vrp.validFrom(),
                vrp.validTo());
    }
}
