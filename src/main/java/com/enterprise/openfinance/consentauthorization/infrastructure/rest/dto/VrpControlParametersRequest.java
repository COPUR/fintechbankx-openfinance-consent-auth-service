package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import com.enterprise.openfinance.consentauthorization.domain.model.VrpControlParameters;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodAlignment;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodType;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodicLimit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * VRP control parameters the TPP declares when creating a consent. Amounts are decimal
 * strings (no sign, no exponent); the domain checks every business rule
 * ({@link VrpControlParameters}) and answers 400 with the field name.
 */
public record VrpControlParametersRequest(
        @NotNull @Pattern(regexp = AMOUNT, message = AMOUNT_MESSAGE) String maximumIndividualAmount,
        @NotBlank String currency,
        @NotEmpty @Size(max = 6) List<@NotNull @Valid PeriodicLimit> periodicLimits,
        @NotNull Instant validFrom,
        @NotNull Instant validTo
) {
    /** Up to 15 integer digits and 4 decimals; the currency's minor units are checked by the domain. */
    public static final String AMOUNT = "^[0-9]{1,15}(\\.[0-9]{1,4})?$";
    public static final String AMOUNT_MESSAGE = "must be a decimal amount without sign or exponent";

    public record PeriodicLimit(
            @NotBlank String periodType,
            @NotBlank String periodAlignment,
            @NotNull @Pattern(regexp = AMOUNT, message = AMOUNT_MESSAGE) String amount
    ) {
        VrpPeriodicLimit toDomain() {
            return new VrpPeriodicLimit(VrpPeriodType.fromCode(periodType), VrpPeriodAlignment.fromCode(periodAlignment),
                    new BigDecimal(amount));
        }
    }

    public VrpControlParameters toDomain() {
        return new VrpControlParameters(new BigDecimal(maximumIndividualAmount), currency,
                periodicLimits.stream().map(PeriodicLimit::toDomain).toList(), validFrom, validTo);
    }
}
