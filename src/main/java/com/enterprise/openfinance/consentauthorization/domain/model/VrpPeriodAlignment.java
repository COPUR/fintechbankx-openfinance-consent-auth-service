package com.enterprise.openfinance.consentauthorization.domain.model;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Where a VRP period starts: CONSENT counts periods from the start of the parameters'
 * validity (validFrom), CALENDAR from calendar boundaries (start of the day, week, month,
 * half-year or year).
 */
public enum VrpPeriodAlignment {
    CONSENT("Consent"),
    CALENDAR("Calendar");

    private final String code;

    VrpPeriodAlignment(String code) {
        this.code = code;
    }

    /** The published code (API and events). */
    public String code() {
        return code;
    }

    /** Exact, case-sensitive match of a published code; anything else is rejected. */
    public static VrpPeriodAlignment fromCode(String code) {
        return Arrays.stream(values()).filter(alignment -> alignment.code.equals(code)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "vrpControlParameters.periodicLimits.periodAlignment must be one of "
                                + Arrays.stream(values()).map(VrpPeriodAlignment::code).collect(Collectors.joining(", "))));
    }
}
