package com.enterprise.openfinance.consentauthorization.domain.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Limits of a variable recurring payment (VRP) consent, declared by the TPP when it
 * creates the consent and shown to the PSU, who authorises them as they are (owner
 * decision "PSU authorises both", 2026-10-08). Fixed from creation: the consent offers no
 * way to replace them and authorization does not change them. The mandate service
 * enforces them on each payment.
 *
 * <p>Rules (fail closed, {@link IllegalArgumentException} naming the field):
 * <ul>
 *   <li>{@code currency}: ISO 4217, three upper-case letters ({@link PaymentAmounts});</li>
 *   <li>{@code maximumIndividualAmount}: greater than zero, at the currency's minor units;</li>
 *   <li>{@code periodicLimits}: at least one, at most one per {@link VrpPeriodType}, each
 *       amount greater than zero and not below {@code maximumIndividualAmount}; kept in
 *       period-length order (Day first);</li>
 *   <li>{@code validFrom} before {@code validTo}. That the window lies within the consent's
 *       lifetime is checked by {@link Consent#create}.</li>
 * </ul>
 */
public record VrpControlParameters(
        BigDecimal maximumIndividualAmount,
        String currency,
        List<VrpPeriodicLimit> periodicLimits,
        Instant validFrom,
        Instant validTo) {

    public VrpControlParameters {
        currency = PaymentAmounts.currency("vrpControlParameters.currency", currency);
        maximumIndividualAmount = PaymentAmounts.amount(
                "vrpControlParameters.maximumIndividualAmount", maximumIndividualAmount, currency);
        if (periodicLimits == null || periodicLimits.isEmpty()) {
            throw new IllegalArgumentException("vrpControlParameters.periodicLimits must contain at least one limit");
        }
        Set<VrpPeriodType> seen = EnumSet.noneOf(VrpPeriodType.class);
        List<VrpPeriodicLimit> normalized = new ArrayList<>(periodicLimits.size());
        for (VrpPeriodicLimit limit : periodicLimits) {
            if (limit == null) {
                throw new IllegalArgumentException("vrpControlParameters.periodicLimits must not contain an empty limit");
            }
            if (!seen.add(limit.periodType())) {
                throw new IllegalArgumentException("vrpControlParameters.periodicLimits must not repeat a periodType");
            }
            BigDecimal amount = PaymentAmounts.amount("vrpControlParameters.periodicLimits.amount", limit.amount(), currency);
            if (amount.compareTo(maximumIndividualAmount) < 0) {
                throw new IllegalArgumentException(
                        "vrpControlParameters.periodicLimits.amount must not be below maximumIndividualAmount");
            }
            normalized.add(new VrpPeriodicLimit(limit.periodType(), limit.periodAlignment(), amount));
        }
        normalized.sort(Comparator.comparing(VrpPeriodicLimit::periodType));
        periodicLimits = List.copyOf(normalized);
        if (validFrom == null || validTo == null) {
            throw new IllegalArgumentException("vrpControlParameters.validFrom and validTo are required");
        }
        if (!validFrom.isBefore(validTo)) {
            throw new IllegalArgumentException("vrpControlParameters.validFrom must be before validTo");
        }
    }

    /** True when the validity window ends by {@code to}. validFrom may precede consent creation. */
    boolean endsBy(Instant to) {
        return !validTo.isAfter(to);
    }
}
