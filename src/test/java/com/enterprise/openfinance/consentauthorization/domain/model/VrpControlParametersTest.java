package com.enterprise.openfinance.consentauthorization.domain.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * VRP control parameters the TPP declares at consent creation (owner decision "PSU
 * authorises both", 2026-10-08). Amounts are in the parameters' currency, at its ISO 4217
 * minor units (AED 2, KWD 3, JPY 0).
 */
class VrpControlParametersTest {

    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2027-05-01T00:00:00Z");

    private static VrpPeriodicLimit limit(VrpPeriodType type, VrpPeriodAlignment alignment, String amount) {
        return new VrpPeriodicLimit(type, alignment, new BigDecimal(amount));
    }

    private static VrpControlParameters aed(String maximumIndividualAmount, VrpPeriodicLimit... limits) {
        return new VrpControlParameters(new BigDecimal(maximumIndividualAmount), "AED", List.of(limits), FROM, TO);
    }

    @Test
    void keepsTheDeclaredLimitsAtTheCurrencysMinorUnits() {
        VrpControlParameters parameters = aed("500",
                limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, "2000"),
                limit(VrpPeriodType.WEEK, VrpPeriodAlignment.CONSENT, "1000.5"));

        assertThat(parameters.maximumIndividualAmount()).isEqualByComparingTo("500").hasScaleOf(2);
        assertThat(parameters.maximumIndividualAmount().toPlainString()).isEqualTo("500.00");
        assertThat(parameters.currency()).isEqualTo("AED");
        assertThat(parameters.validFrom()).isEqualTo(FROM);
        assertThat(parameters.validTo()).isEqualTo(TO);
        assertThat(parameters.periodicLimits())
                .extracting(l -> l.periodType().code() + "/" + l.periodAlignment().code() + "=" + l.amount().toPlainString())
                .as("ordered by period length, amounts at two decimals")
                .containsExactly("Week/Consent=1000.50", "Month/Calendar=2000.00");
    }

    @Test
    void usesTheMinorUnitsOfEachCurrency() {
        VrpControlParameters kwd = new VrpControlParameters(new BigDecimal("1.250"), "KWD",
                List.of(limit(VrpPeriodType.DAY, VrpPeriodAlignment.CALENDAR, "10")), FROM, TO);
        VrpControlParameters jpy = new VrpControlParameters(new BigDecimal("1000"), "JPY",
                List.of(limit(VrpPeriodType.YEAR, VrpPeriodAlignment.CONSENT, "120000")), FROM, TO);

        assertThat(kwd.maximumIndividualAmount().toPlainString()).isEqualTo("1.250");
        assertThat(kwd.periodicLimits().get(0).amount().toPlainString()).isEqualTo("10.000");
        assertThat(jpy.maximumIndividualAmount().toPlainString()).isEqualTo("1000");
    }

    @Test
    void theMaximumPerPaymentMustBePositive() {
        for (String amount : new String[] {"0", "0.00", "-1"}) {
            assertThatThrownBy(() -> aed(amount, limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, "100")))
                    .as(amount)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("vrpControlParameters.maximumIndividualAmount must be greater than zero");
        }
    }

    @Test
    void amountsMayNotHaveMoreDecimalsThanTheCurrency() {
        assertThatThrownBy(() -> aed("500.005", limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, "2000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.maximumIndividualAmount has more decimal places than the currency allows");
        assertThatThrownBy(() -> new VrpControlParameters(new BigDecimal("100.5"), "JPY",
                List.of(limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, "2000")), FROM, TO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.maximumIndividualAmount has more decimal places than the currency allows");
        assertThatThrownBy(() -> aed("500", limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, "2000.001")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.periodicLimits.amount has more decimal places than the currency allows");
    }

    @Test
    void amountsHaveAtMostFifteenIntegerDigits() {
        VrpControlParameters largest = aed("999999999999999.99",
                limit(VrpPeriodType.YEAR, VrpPeriodAlignment.CALENDAR, "999999999999999.99"));
        assertThat(largest.maximumIndividualAmount().toPlainString()).isEqualTo("999999999999999.99");

        assertThatThrownBy(() -> aed("1000000000000000", limit(VrpPeriodType.YEAR, VrpPeriodAlignment.CALENDAR, "1000000000000000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.maximumIndividualAmount must have at most 15 integer digits");
    }

    @Test
    void everyPeriodicLimitIsPositiveAndNotBelowTheMaximumPerPayment() {
        assertThatThrownBy(() -> new VrpPeriodicLimit(VrpPeriodType.DAY, VrpPeriodAlignment.CALENDAR, BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.periodicLimits.amount must be greater than zero");
        assertThatThrownBy(() -> aed("500", limit(VrpPeriodType.DAY, VrpPeriodAlignment.CALENDAR, "499.99")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.periodicLimits.amount must not be below maximumIndividualAmount");

        VrpControlParameters equal = aed("500", limit(VrpPeriodType.DAY, VrpPeriodAlignment.CALENDAR, "500.00"));
        assertThat(equal.periodicLimits().get(0).amount()).isEqualByComparingTo("500");
    }

    @Test
    void atLeastOnePeriodicLimitAndNoPeriodTypeTwice() {
        assertThatThrownBy(() -> aed("500"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.periodicLimits must contain at least one limit");
        assertThatThrownBy(() -> new VrpControlParameters(new BigDecimal("500"), "AED", null, FROM, TO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.periodicLimits must contain at least one limit");
        assertThatThrownBy(() -> aed("500",
                limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, "2000"),
                limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CONSENT, "3000")))
                .as("same period type, even with another alignment")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.periodicLimits must not repeat a periodType");

        VrpControlParameters all = aed("500",
                limit(VrpPeriodType.YEAR, VrpPeriodAlignment.CALENDAR, "60000"),
                limit(VrpPeriodType.HALF_YEAR, VrpPeriodAlignment.CALENDAR, "30000"),
                limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, "5000"),
                limit(VrpPeriodType.FORTNIGHT, VrpPeriodAlignment.CONSENT, "2500"),
                limit(VrpPeriodType.WEEK, VrpPeriodAlignment.CONSENT, "1500"),
                limit(VrpPeriodType.DAY, VrpPeriodAlignment.CONSENT, "500"));
        assertThat(all.periodicLimits()).extracting(VrpPeriodicLimit::periodType)
                .containsExactly(VrpPeriodType.DAY, VrpPeriodType.WEEK, VrpPeriodType.FORTNIGHT, VrpPeriodType.MONTH,
                        VrpPeriodType.HALF_YEAR, VrpPeriodType.YEAR);
    }

    @Test
    void theValidityWindowIsNotEmpty() {
        List<VrpPeriodicLimit> limits = List.of(limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, "2000"));
        assertThatThrownBy(() -> new VrpControlParameters(new BigDecimal("500"), "AED", limits, TO, TO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.validFrom must be before validTo");
        assertThatThrownBy(() -> new VrpControlParameters(new BigDecimal("500"), "AED", limits, TO, FROM))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.validFrom must be before validTo");
        assertThatThrownBy(() -> new VrpControlParameters(new BigDecimal("500"), "AED", limits, null, TO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.validFrom and validTo are required");
    }

    @Test
    void theCurrencyIsAnIso4217CodeWithMinorUnits() {
        List<VrpPeriodicLimit> limits = List.of(limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, "2000"));
        for (String currency : new String[] {"aed", "AE", "AEDX", "ZZZ", "XAU", " AED", ""}) {
            assertThatThrownBy(() -> new VrpControlParameters(new BigDecimal("500"), currency, limits, FROM, TO))
                    .as(currency)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("vrpControlParameters.currency must be an ISO 4217 currency code");
        }
        assertThatThrownBy(() -> new VrpControlParameters(new BigDecimal("500"), null, limits, FROM, TO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.currency must be an ISO 4217 currency code");
    }

    @Test
    void periodTypesAndAlignmentsAreAClosedSetOfCodes() {
        assertThat(VrpPeriodType.values()).extracting(VrpPeriodType::code)
                .containsExactly("Day", "Week", "Fortnight", "Month", "Half-year", "Year");
        assertThat(VrpPeriodAlignment.values()).extracting(VrpPeriodAlignment::code).containsExactly("Consent", "Calendar");
        assertThat(VrpPeriodType.fromCode("Half-year")).isEqualTo(VrpPeriodType.HALF_YEAR);
        assertThat(VrpPeriodAlignment.fromCode("Calendar")).isEqualTo(VrpPeriodAlignment.CALENDAR);

        for (String code : new String[] {"month", "MONTH", "Quarter", "HALF_YEAR", "", " Month"}) {
            assertThatThrownBy(() -> VrpPeriodType.fromCode(code)).as(code)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("vrpControlParameters.periodicLimits.periodType must be one of Day, Week, Fortnight, Month, Half-year, Year");
        }
        assertThatThrownBy(() -> VrpPeriodAlignment.fromCode(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.periodicLimits.periodAlignment must be one of Consent, Calendar");
        assertThatThrownBy(() -> new VrpPeriodicLimit(null, VrpPeriodAlignment.CALENDAR, BigDecimal.TEN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.periodicLimits.periodType is required");
        assertThatThrownBy(() -> new VrpPeriodicLimit(VrpPeriodType.DAY, null, BigDecimal.TEN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters.periodicLimits.periodAlignment is required");
    }

    @Test
    void isImmutable() {
        List<VrpPeriodicLimit> limits = new ArrayList<>(List.of(limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, "2000")));
        VrpControlParameters parameters = new VrpControlParameters(new BigDecimal("500"), "AED", limits, FROM, TO);

        limits.add(limit(VrpPeriodType.DAY, VrpPeriodAlignment.CALENDAR, "600"));

        assertThat(parameters.periodicLimits()).hasSize(1);
        assertThatThrownBy(() -> parameters.periodicLimits().add(limit(VrpPeriodType.DAY, VrpPeriodAlignment.CALENDAR, "600")))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(parameters).isEqualTo(new VrpControlParameters(new BigDecimal("500.00"), "AED",
                List.of(limit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, "2000.00")), FROM, TO));
    }
}
