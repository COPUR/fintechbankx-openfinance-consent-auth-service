package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import com.enterprise.openfinance.consentauthorization.application.ConsentQueryBudget;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "openfinance.consent.query")
public class ConsentQueryBudgetProperties {

    private boolean boundedListEnabled = true;

    @Min(1)
    @Max(500)
    private int defaultLimit = 50;

    @Min(1)
    @Max(1000)
    private int maxLimit = 200;

    @Min(1)
    private int maxSqlStatements = 25;

    @Min(0)
    @Max(50)
    private int maxInlineExpiries = 3;

    @Min(10)
    private long maxListLatencyMs = 500L;

    public boolean isBoundedListEnabled() {
        return boundedListEnabled;
    }

    public void setBoundedListEnabled(boolean boundedListEnabled) {
        this.boundedListEnabled = boundedListEnabled;
    }

    public int getDefaultLimit() {
        return defaultLimit;
    }

    public void setDefaultLimit(int defaultLimit) {
        this.defaultLimit = defaultLimit;
    }

    public int getMaxLimit() {
        return maxLimit;
    }

    public void setMaxLimit(int maxLimit) {
        this.maxLimit = maxLimit;
    }

    public int getMaxSqlStatements() {
        return maxSqlStatements;
    }

    public void setMaxSqlStatements(int maxSqlStatements) {
        this.maxSqlStatements = maxSqlStatements;
    }

    public int getMaxInlineExpiries() {
        return maxInlineExpiries;
    }

    public void setMaxInlineExpiries(int maxInlineExpiries) {
        this.maxInlineExpiries = maxInlineExpiries;
    }

    public long getMaxListLatencyMs() {
        return maxListLatencyMs;
    }

    public void setMaxListLatencyMs(long maxListLatencyMs) {
        this.maxListLatencyMs = maxListLatencyMs;
    }

    public ConsentQueryBudget toBudget() {
        int clampedDefault = Math.min(defaultLimit, maxLimit);
        return new ConsentQueryBudget(
                boundedListEnabled,
                clampedDefault,
                maxLimit,
                maxSqlStatements,
                maxInlineExpiries,
                maxListLatencyMs);
    }
}
