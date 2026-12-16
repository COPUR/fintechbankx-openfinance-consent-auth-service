package com.enterprise.openfinance.consentauthorization.domain.model;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Format of a declared bulk payment file. Closed set: the schemas named by the bulk
 * payments design (corporate treasury and bulk payments HLD of the bulk orchestration
 * service: PAIN.001, CSV, JSON). Adding a type is a contract change for every reader.
 */
public enum BulkFileType {
    CSV("CSV"),
    JSON("JSON"),
    PAIN_001("PAIN.001");

    private final String code;

    BulkFileType(String code) {
        this.code = code;
    }

    /** The published code (API and events). */
    public String code() {
        return code;
    }

    /** Exact, case-sensitive match of a published code; anything else is rejected. */
    public static BulkFileType fromCode(String code) {
        return Arrays.stream(values()).filter(type -> type.code.equals(code)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("bulkFileDeclaration.fileType must be one of "
                        + Arrays.stream(values()).map(BulkFileType::code).collect(Collectors.joining(", "))));
    }
}
