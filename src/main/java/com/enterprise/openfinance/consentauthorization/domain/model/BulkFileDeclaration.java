package com.enterprise.openfinance.consentauthorization.domain.model;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/**
 * The bulk payment file a TPP declares when it creates a bulk consent, shown to the PSU,
 * who authorises exactly this file (owner decision "PSU authorises both", 2026-10-08).
 * Fixed from creation. The bulk service must refuse a file that does not match it.
 *
 * <p>Rules (fail closed, {@link IllegalArgumentException} naming the field):
 * {@code fileHash} is the SHA-256 digest of the file as exactly 64 lowercase hex
 * characters; {@code fileType} one of {@link BulkFileType}; {@code transactionCount} at
 * least 1; {@code controlSum} (sum of all amounts in the file) greater than zero, at the
 * minor units of {@code currency} (ISO 4217, {@link PaymentAmounts}).
 */
public record BulkFileDeclaration(
        String fileHash,
        BulkFileType fileType,
        int transactionCount,
        BigDecimal controlSum,
        String currency) {

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    public BulkFileDeclaration {
        if (fileHash == null || !SHA256_HEX.matcher(fileHash).matches()) {
            throw new IllegalArgumentException(
                    "bulkFileDeclaration.fileHash must be a SHA-256 digest as 64 lowercase hex characters");
        }
        if (fileType == null) {
            throw new IllegalArgumentException("bulkFileDeclaration.fileType is required");
        }
        if (transactionCount < 1) {
            throw new IllegalArgumentException("bulkFileDeclaration.transactionCount must be at least 1");
        }
        if (controlSum == null || controlSum.signum() <= 0) {
            throw new IllegalArgumentException("bulkFileDeclaration.controlSum must be greater than zero");
        }
        currency = PaymentAmounts.currency("bulkFileDeclaration.currency", currency);
        controlSum = PaymentAmounts.amount("bulkFileDeclaration.controlSum", controlSum, currency);
    }
}
