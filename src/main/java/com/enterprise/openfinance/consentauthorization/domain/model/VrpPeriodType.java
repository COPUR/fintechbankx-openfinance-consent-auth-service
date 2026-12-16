package com.enterprise.openfinance.consentauthorization.domain.model;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Length of a VRP periodic limit's period, in the Open Banking VRP vocabulary. The
 * declaration order is the period length, and periodic limits are kept in this order.
 */
public enum VrpPeriodType {
    DAY("Day"),
    WEEK("Week"),
    FORTNIGHT("Fortnight"),
    MONTH("Month"),
    HALF_YEAR("Half-year"),
    YEAR("Year");

    private final String code;

    VrpPeriodType(String code) {
        this.code = code;
    }

    /** The published code (API and events), for example "Half-year". */
    public String code() {
        return code;
    }

    /** Exact, case-sensitive match of a published code; anything else is rejected. */
    public static VrpPeriodType fromCode(String code) {
        return Arrays.stream(values()).filter(type -> type.code.equals(code)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "vrpControlParameters.periodicLimits.periodType must be one of " + codes()));
    }

    private static String codes() {
        return Arrays.stream(values()).map(VrpPeriodType::code).collect(Collectors.joining(", "));
    }
}
