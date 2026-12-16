package com.enterprise.openfinance.consentauthorization.domain.model;

import java.math.BigDecimal;

/**
 * Most that may be paid under the VRP consent in one period. The amount is in the
 * currency of the enclosing {@link VrpControlParameters}, which also brings it to the
 * currency's minor units and checks it is not below the maximum per payment.
 */
public record VrpPeriodicLimit(VrpPeriodType periodType, VrpPeriodAlignment periodAlignment, BigDecimal amount) {

    public VrpPeriodicLimit {
        if (periodType == null) {
            throw new IllegalArgumentException("vrpControlParameters.periodicLimits.periodType is required");
        }
        if (periodAlignment == null) {
            throw new IllegalArgumentException("vrpControlParameters.periodicLimits.periodAlignment is required");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("vrpControlParameters.periodicLimits.amount must be greater than zero");
        }
    }
}
