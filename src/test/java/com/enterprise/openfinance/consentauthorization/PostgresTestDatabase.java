package com.enterprise.openfinance.consentauthorization;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.springframework.test.context.DynamicPropertyRegistry;

import java.util.Map;

/**
 * PostgreSQL for integration tests, from TEST_DB_URL (TEST_DB_USERNAME,
 * TEST_DB_PASSWORD). GitHub ci/test provides a service container; the Jenkinsfile
 * Quality Gate starts a throwaway postgres:16. Flyway builds
 * sc_of_consent_authorization and Hibernate validates the mappings against it.
 *
 * <p>Without TEST_DB_URL the tests are skipped on a developer machine but fail in
 * CI (CI=true, as GitHub Actions and GitLab set it, or JENKINS_URL): the
 * single-use authorization code, optimistic locking and outbox ordering are
 * proven only here, so a pipeline must never go green by skipping them.
 */
public final class PostgresTestDatabase {

    private PostgresTestDatabase() {
    }

    /** Call from a static @BeforeAll. */
    public static void assumeAvailable() {
        assumeAvailable(System.getenv());
    }

    static void assumeAvailable(Map<String, String> env) {
        if (url(env) != null) {
            return;
        }
        if (runsInCi(env)) {
            Assertions.fail("TEST_DB_URL is not set in CI: the PostgreSQL integration tests must run, not be skipped");
        }
        Assumptions.abort("Set TEST_DB_URL to run PostgreSQL integration tests");
    }

    static boolean runsInCi(Map<String, String> env) {
        return "true".equalsIgnoreCase(env.getOrDefault("CI", "").trim())
                || !env.getOrDefault("JENKINS_URL", "").isBlank();
    }

    public static void register(DynamicPropertyRegistry registry) {
        Map<String, String> env = System.getenv();
        String url = url(env);
        if (url == null) {
            return;
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> env(env, "TEST_DB_USERNAME", "consent_test"));
        registry.add("spring.datasource.password", () -> env(env, "TEST_DB_PASSWORD", "consent_test"));
    }

    private static String url(Map<String, String> env) {
        String value = env.get("TEST_DB_URL");
        return value == null || value.isBlank() ? null : value;
    }

    private static String env(Map<String, String> env, String name, String fallback) {
        String value = env.get(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
