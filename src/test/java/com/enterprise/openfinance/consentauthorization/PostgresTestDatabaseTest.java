package com.enterprise.openfinance.consentauthorization;

import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;
import org.opentest4j.TestAbortedException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The single-use authorization-code guarantee and the outbox ordering are proven
 * only by the PostgreSQL tests, so a pipeline must never go green by skipping them.
 */
class PostgresTestDatabaseTest {

    @Test
    void skipsOnADeveloperMachineWithoutADatabase() {
        assertThatThrownBy(() -> PostgresTestDatabase.assumeAvailable(Map.of()))
                .isInstanceOf(TestAbortedException.class);
    }

    @Test
    void failsInGitHubActionsOrGitLabWithoutADatabase() {
        assertThatThrownBy(() -> PostgresTestDatabase.assumeAvailable(Map.of("CI", "true")))
                .isInstanceOf(AssertionFailedError.class)
                .hasMessageContaining("TEST_DB_URL");
        assertThatThrownBy(() -> PostgresTestDatabase.assumeAvailable(Map.of("CI", "true", "TEST_DB_URL", " ")))
                .isInstanceOf(AssertionFailedError.class);
    }

    @Test
    void failsInJenkinsWithoutADatabase() {
        assertThatThrownBy(() -> PostgresTestDatabase.assumeAvailable(Map.of("JENKINS_URL", "https://jenkins.example/")))
                .isInstanceOf(AssertionFailedError.class)
                .hasMessageContaining("TEST_DB_URL");
    }

    @Test
    void runsWhenADatabaseIsConfigured() {
        assertThatCode(() -> PostgresTestDatabase.assumeAvailable(
                Map.of("CI", "true", "TEST_DB_URL", "jdbc:postgresql://localhost:5432/db_of_consent_authorization_test")))
                .doesNotThrowAnyException();
    }
}
