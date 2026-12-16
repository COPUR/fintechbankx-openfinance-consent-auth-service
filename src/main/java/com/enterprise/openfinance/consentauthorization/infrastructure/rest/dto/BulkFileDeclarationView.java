package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileDeclaration;

/** The bulk file as declared at creation, in the consent views; controlSum at the currency's minor units. */
public record BulkFileDeclarationView(
        String fileHash,
        String fileType,
        int transactionCount,
        String controlSum,
        String currency
) {
    /** Null when the consent has none, so the views leave the key out. */
    public static BulkFileDeclarationView from(BulkFileDeclaration bulk) {
        if (bulk == null) {
            return null;
        }
        return new BulkFileDeclarationView(bulk.fileHash(), bulk.fileType().code(), bulk.transactionCount(),
                bulk.controlSum().toPlainString(), bulk.currency());
    }
}
