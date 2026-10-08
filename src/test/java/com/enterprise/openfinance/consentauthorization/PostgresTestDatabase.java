package com.enterprise.openfinance.consentauthorization;

import org.junit.jupiter.api.Assumptions;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * PostgreSQL for integration tests, supplied through TEST_DB_URL (a service
 * container in required-gates.yml, or a local database). Without it the tests are
 * skipped, not failed. Flyway builds sc_of_consent_authorization and Hibernate
 * validates the mappings against it.
 */
public final class PostgresTestDatabase {

    private PostgresTestDatabase() {
    }

    /** Call from a static @BeforeAll so the class is skipped without a database. */
    public static void assumeAvailable() {
        Assumptions.assumeTrue(url() != null, "Set TEST_DB_URL to run PostgreSQL integration tests");
    }

    public static void register(DynamicPropertyRegistry registry) {
        String url = url();
        if (url == null) {
            return;
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> env("TEST_DB_USERNAME", "consent_test"));
        registry.add("spring.datasource.password", () -> env("TEST_DB_PASSWORD", "consent_test"));
    }

    private static String url() {
        String value = System.getenv("TEST_DB_URL");
        return value == null || value.isBlank() ? null : value;
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
