package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileDeclaration;
import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileType;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.math.BigDecimal;

/**
 * The bulk file the TPP declares when creating a bulk consent. The control sum is a
 * decimal string (no sign, no exponent) and the transaction count a JSON integer; the
 * domain checks every business rule ({@link BulkFileDeclaration}) and answers 400 with
 * the field name.
 */
public record BulkFileDeclarationRequest(
        @NotBlank String fileHash,
        @NotBlank String fileType,
        @NotNull @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer transactionCount,
        @NotNull @Pattern(regexp = VrpControlParametersRequest.AMOUNT, message = VrpControlParametersRequest.AMOUNT_MESSAGE)
        String controlSum,
        @NotBlank String currency
) {
    public BulkFileDeclaration toDomain() {
        return new BulkFileDeclaration(fileHash, BulkFileType.fromCode(fileType), transactionCount,
                new BigDecimal(controlSum), currency);
    }
}
