package com.enterprise.openfinance.consentauthorization.application;

/**
 * Runtime query and inline-expiry budgets for customer consent listings.
 * Values are injected from {@code openfinance.consent.query.*} configuration.
 */
public record ConsentQueryBudget(
        boolean boundedListEnabled,
        int defaultLimit,
        int maxLimit,
        int maxSqlStatements,
        int maxInlineExpiries,
        long maxListLatencyMs) {

    public static ConsentQueryBudget defaults() {
        return new ConsentQueryBudget(true, 50, 200, 25, 3, 500L);
    }

    public int effectiveListLimit() {
        int candidate = boundedListEnabled ? defaultLimit : maxLimit;
        return Math.max(1, Math.min(candidate, maxLimit));
    }
}
