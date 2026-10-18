package com.enterprise.openfinance.consentauthorization.infrastructure.persistence;

import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodAlignment;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodType;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodicLimit;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Row of sc_of_consent_authorization.consent_vrp_periodic_limits (V10): one periodic
 * limit of the VRP control parameters declared at creation. Identified by its period
 * type within the consent (the table's primary key); written once, never updated.
 */
@Embeddable
public class VrpPeriodicLimitEmbeddable {

    @Enumerated(EnumType.STRING)
    @Column(name = "period_type", nullable = false, updatable = false, length = 16)
    private VrpPeriodType periodType;

    @Enumerated(EnumType.STRING)
    @Column(name = "period_alignment", nullable = false, updatable = false, length = 16)
    private VrpPeriodAlignment periodAlignment;

    @Column(name = "amount", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    protected VrpPeriodicLimitEmbeddable() {
    }

    static VrpPeriodicLimitEmbeddable fromDomain(VrpPeriodicLimit limit) {
        VrpPeriodicLimitEmbeddable row = new VrpPeriodicLimitEmbeddable();
        row.periodType = limit.periodType();
        row.periodAlignment = limit.periodAlignment();
        row.amount = limit.amount();
        return row;
    }

    VrpPeriodicLimit toDomain() {
        return new VrpPeriodicLimit(periodType, periodAlignment, amount);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof VrpPeriodicLimitEmbeddable that && periodType == that.periodType;
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(periodType);
    }
}
