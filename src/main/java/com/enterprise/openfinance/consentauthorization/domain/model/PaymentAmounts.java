package com.enterprise.openfinance.consentauthorization.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.regex.Pattern;

/**
 * Amount and currency rules shared by the payment controls a TPP declares on a consent
 * ({@link VrpControlParameters}, {@link BulkFileDeclaration}). Fail closed:
 * <ul>
 *   <li>a currency is an ISO 4217 code known to the JDK, exactly three upper-case letters,
 *       with minor units (so XAU or XXX are refused);</li>
 *   <li>an amount is greater than zero, has at most {@value #MAX_INTEGER_DIGITS} integer digits
 *       and no more decimal places than the currency's minor units, and is kept at exactly those
 *       minor units (AED 500 becomes 500.00, KWD 1.25 becomes 1.250). Nothing is rounded: an
 *       amount with more decimal places is rejected.</li>
 * </ul>
 * Messages name the field only, never the submitted value.
 */
final class PaymentAmounts {

    static final int MAX_INTEGER_DIGITS = 15;
    private static final Pattern CURRENCY_CODE = Pattern.compile("[A-Z]{3}");

    private PaymentAmounts() {
    }

    static String currency(String field, String code) {
        if (code == null || !CURRENCY_CODE.matcher(code).matches()) {
            throw new IllegalArgumentException(field + " must be an ISO 4217 currency code");
        }
        try {
            if (Currency.getInstance(code).getDefaultFractionDigits() < 0) {
                throw new IllegalArgumentException(field + " must be an ISO 4217 currency code");
            }
        } catch (IllegalArgumentException unknown) {
            throw new IllegalArgumentException(field + " must be an ISO 4217 currency code");
        }
        return code;
    }

    /** The amount at the currency's minor units; {@code currency} must already be valid. */
    static BigDecimal amount(String field, BigDecimal amount, String currency) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException(field + " must be greater than zero");
        }
        int minorUnits = Currency.getInstance(currency).getDefaultFractionDigits();
        if (amount.stripTrailingZeros().scale() > minorUnits) {
            throw new IllegalArgumentException(field + " has more decimal places than the currency allows");
        }
        BigDecimal scaled = amount.setScale(minorUnits, RoundingMode.UNNECESSARY);
        if (scaled.precision() - scaled.scale() > MAX_INTEGER_DIGITS) {
            throw new IllegalArgumentException(field + " must have at most " + MAX_INTEGER_DIGITS + " integer digits");
        }
        return scaled;
    }
}
