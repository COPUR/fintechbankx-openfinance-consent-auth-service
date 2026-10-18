package com.enterprise.openfinance.consentauthorization.domain.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The bulk file the TPP declares at consent creation: what the PSU authorises and what
 * the bulk payment must later match (owner decision "PSU authorises both", 2026-10-08).
 */
class BulkFileDeclarationTest {

    /** SHA-256 of the empty string, lowercase hex. */
    static final String SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    @Test
    void keepsTheDeclarationWithTheControlSumAtTheCurrencysMinorUnits() {
        BulkFileDeclaration declaration = new BulkFileDeclaration(SHA256, BulkFileType.CSV, 3, new BigDecimal("1250.5"), "AED");

        assertThat(declaration.fileHash()).isEqualTo(SHA256);
        assertThat(declaration.fileType().code()).isEqualTo("CSV");
        assertThat(declaration.transactionCount()).isEqualTo(3);
        assertThat(declaration.controlSum().toPlainString()).isEqualTo("1250.50");
        assertThat(declaration.currency()).isEqualTo("AED");
    }

    @Test
    void theHashIsExactlySixtyFourLowercaseHexCharacters() {
        for (String hash : new String[] {
                SHA256.toUpperCase(),
                SHA256.substring(1),
                SHA256 + "0",
                SHA256.substring(0, 63) + "g",
                "47DEQpj8HBSa-_TImW-5JCeuQeRkm5NMpJWZG3hSuFU",
                "",
                " " + SHA256.substring(1)}) {
            assertThatThrownBy(() -> new BulkFileDeclaration(hash, BulkFileType.CSV, 1, BigDecimal.ONE, "AED"))
                    .as(hash)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("bulkFileDeclaration.fileHash must be a SHA-256 digest as 64 lowercase hex characters");
        }
        assertThatThrownBy(() -> new BulkFileDeclaration(null, BulkFileType.CSV, 1, BigDecimal.ONE, "AED"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("bulkFileDeclaration.fileHash must be a SHA-256 digest as 64 lowercase hex characters");
    }

    @Test
    void atLeastOneTransaction() {
        for (int count : new int[] {0, -1}) {
            assertThatThrownBy(() -> new BulkFileDeclaration(SHA256, BulkFileType.CSV, count, BigDecimal.ONE, "AED"))
                    .as(Integer.toString(count))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("bulkFileDeclaration.transactionCount must be at least 1");
        }
    }

    @Test
    void theControlSumIsPositiveInTheCurrencysMinorUnits() {
        for (String sum : new String[] {"0", "-0.01"}) {
            assertThatThrownBy(() -> new BulkFileDeclaration(SHA256, BulkFileType.CSV, 1, new BigDecimal(sum), "AED"))
                    .as(sum)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("bulkFileDeclaration.controlSum must be greater than zero");
        }
        assertThatThrownBy(() -> new BulkFileDeclaration(SHA256, BulkFileType.CSV, 1, null, "AED"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("bulkFileDeclaration.controlSum must be greater than zero");
        assertThatThrownBy(() -> new BulkFileDeclaration(SHA256, BulkFileType.CSV, 1, new BigDecimal("10.001"), "AED"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("bulkFileDeclaration.controlSum has more decimal places than the currency allows");
        assertThatThrownBy(() -> new BulkFileDeclaration(SHA256, BulkFileType.CSV, 1, BigDecimal.ONE, "usd"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("bulkFileDeclaration.currency must be an ISO 4217 currency code");
    }

    @Test
    void theFileTypeIsAClosedSet() {
        assertThat(BulkFileType.values()).extracting(BulkFileType::code).containsExactly("CSV", "JSON", "PAIN.001");
        assertThat(BulkFileType.fromCode("PAIN.001")).isEqualTo(BulkFileType.PAIN_001);

        for (String code : new String[] {"csv", "XML", "PAIN_001", "pain.001", "", "MT101"}) {
            assertThatThrownBy(() -> BulkFileType.fromCode(code)).as(code)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("bulkFileDeclaration.fileType must be one of CSV, JSON, PAIN.001");
        }
        assertThatThrownBy(() -> new BulkFileDeclaration(SHA256, null, 1, BigDecimal.ONE, "AED"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("bulkFileDeclaration.fileType is required");
    }

    @Test
    void equalDeclarationsAreEqualWhateverTheScaleOfTheInput() {
        assertThat(new BulkFileDeclaration(SHA256, BulkFileType.JSON, 2, new BigDecimal("10"), "AED"))
                .isEqualTo(new BulkFileDeclaration(SHA256, BulkFileType.JSON, 2, new BigDecimal("10.00"), "AED"));
    }
}
