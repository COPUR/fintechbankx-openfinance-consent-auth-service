package com.enterprise.openfinance.consentauthorization.infrastructure.persistence.migration;

import com.enterprise.openfinance.consentauthorization.PostgresTestDatabase;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The migration (owner) role owns the schema and runs Flyway; the runtime role
 * only gets DML on the service's tables. Runs against a throwaway database on
 * the TEST_DB_URL server; skipped when the test user cannot create databases
 * and roles.
 */
@Tag("integration")
class RuntimeRolePostgresIntegrationTest {

    private static final String SUFFIX = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    private static final String DATABASE = "consent_roles_it_" + SUFFIX;
    private static final String OWNER = "consent_owner_it_" + SUFFIX;
    private static final String RUNTIME = "consent_app_it_" + SUFFIX;
    private static final String OWNER_SECRET = "owner-" + SUFFIX;
    private static final String RUNTIME_SECRET = "app-" + SUFFIX;
    private static final String SCHEMA = DatabaseMigrationCommand.SCHEMA;
    /** The test database is a plain local PostgreSQL: the migration's TLS check is switched off (tests only). */
    private static final String NO_TLS = "false";

    private static String adminUrl;
    private static String databaseUrl;

    @BeforeAll
    static void createDatabaseAndRoles() throws SQLException {
        PostgresTestDatabase.assumeAvailable();
        adminUrl = System.getenv("TEST_DB_URL");
        try (Connection admin = admin(adminUrl); Statement sql = admin.createStatement()) {
            ResultSet rights = sql.executeQuery(
                    "select rolsuper or (rolcreatedb and rolcreaterole) from pg_roles where rolname = current_user");
            rights.next();
            Assumptions.assumeTrue(rights.getBoolean(1), "test user cannot create databases and roles");
            sql.execute("CREATE DATABASE " + DATABASE);
            // db/bootstrap/01_roles_and_schema.sql, inlined for JDBC.
            sql.execute("CREATE ROLE " + OWNER + " LOGIN PASSWORD '" + OWNER_SECRET + "'");
            sql.execute("CREATE ROLE " + RUNTIME + " LOGIN PASSWORD '" + RUNTIME_SECRET + "'");
            // As 01_roles_and_schema.sql does for RDS: a non-superuser admin (CREATEDB and
            // CREATEROLE) must be able to SET ROLE to the owner to create its schema. On
            // PostgreSQL 16 the creator already holds ADMIN on the new role (so it counts as
            // MEMBER) but not SET, hence the SET check.
            ResultSet member = sql.executeQuery("select pg_has_role(current_user, '" + OWNER + "', 'SET')");
            member.next();
            if (!member.getBoolean(1)) {
                sql.execute("GRANT " + OWNER + " TO current_user");
            }
            sql.execute("GRANT CONNECT ON DATABASE " + DATABASE + " TO " + OWNER + ", " + RUNTIME);
        }
        databaseUrl = adminUrl.replaceFirst("/[^/?]+(\\?|$)", "/" + DATABASE + "$1");
        try (Connection admin = admin(databaseUrl); Statement sql = admin.createStatement()) {
            sql.execute("REVOKE CREATE ON SCHEMA public FROM PUBLIC");
            sql.execute("CREATE SCHEMA " + SCHEMA + " AUTHORIZATION " + OWNER);
        }
    }

    @AfterAll
    static void dropDatabaseAndRoles() throws SQLException {
        if (adminUrl == null) {
            return;
        }
        try (Connection admin = admin(adminUrl); Statement sql = admin.createStatement()) {
            sql.execute("DROP DATABASE IF EXISTS " + DATABASE + " WITH (FORCE)");
            sql.execute("DROP ROLE IF EXISTS " + RUNTIME);
            sql.execute("DROP ROLE IF EXISTS " + OWNER);
        }
    }

    @Test
    void ownerMigratesRuntimeRoleGetsDmlOnlyAndReRunsChangeNothing() throws SQLException {
        Map<String, String> env = Map.of("DB_URL", databaseUrl, "FLYWAY_USER", OWNER, "FLYWAY_PASSWORD", OWNER_SECRET,
                "DB_RUNTIME_ROLE", RUNTIME, "FINTECHBANKX_TLS_ENFORCE", NO_TLS);

        MigrateResult first = DatabaseMigrationCommand.migrate(env::get);
        MigrateResult second = DatabaseMigrationCommand.migrate(env::get);

        assertThat(first.migrationsExecuted).isGreaterThanOrEqualTo(6); // V1..V5 + R__runtime_role_grants
        assertThat(second.migrationsExecuted).isZero();

        try (Connection runtime = DriverManager.getConnection(databaseUrl, RUNTIME, RUNTIME_SECRET);
             Statement sql = runtime.createStatement()) {
            sql.execute("SET search_path = " + SCHEMA);
            sql.execute("INSERT INTO consents (consent_id, customer_id, participant_id, purpose, status, created_at, expires_at) "
                    + "VALUES ('CONSENT-RT', 'CUST-RT', 'TPP-RT', 'PFM', 'PENDING', now(), now() + interval '1 day')");
            sql.execute("INSERT INTO consent_accounts (consent_id, account_id) VALUES ('CONSENT-RT', 'ACC-1')");
            sql.execute("INSERT INTO outbox_event (event_id, aggregate_type, aggregate_id, aggregate_version, event_type, "
                    + "topic, payload, correlation_id, occurred_at) VALUES (gen_random_uuid(), 'Consent', 'CONSENT-RT', 0, "
                    + "'OpenFinance.Consent.Created.v1', 'evt.of.consent.v1', '{}'::jsonb, 'corr', now())");
            sql.execute("UPDATE outbox_event SET status = 'PARKED', parked_at = now(), parked_reason = 'runtime role check' WHERE aggregate_id = 'CONSENT-RT'");
            sql.execute("DELETE FROM dpop_proof_jti");

            assertThatThrownBy(() -> sql.execute("CREATE TABLE " + SCHEMA + ".sneaky (id int)"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> sql.execute("DROP TABLE consents"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("must be owner");
            assertThatThrownBy(() -> sql.execute("ALTER TABLE consents ADD COLUMN x int"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("must be owner");
            assertThatThrownBy(() -> sql.execute("DELETE FROM flyway_schema_history"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
        }
    }

    @Test
    void migrationFailsLoudlyWhenTheRuntimeRoleIsMissing() throws SQLException {
        String otherDatabase = DATABASE + "_x";
        try (Connection admin = admin(adminUrl); Statement sql = admin.createStatement()) {
            sql.execute("CREATE DATABASE " + otherDatabase + " OWNER " + OWNER);
        }
        try {
            String url = adminUrl.replaceFirst("/[^/?]+(\\?|$)", "/" + otherDatabase + "$1");
            try (Connection admin = admin(url); Statement sql = admin.createStatement()) {
                sql.execute("CREATE SCHEMA " + SCHEMA + " AUTHORIZATION " + OWNER);
            }
            Map<String, String> env = Map.of("DB_URL", url, "FLYWAY_USER", OWNER, "FLYWAY_PASSWORD", OWNER_SECRET,
                    "DB_RUNTIME_ROLE", "no_such_role_" + SUFFIX, "FINTECHBANKX_TLS_ENFORCE", NO_TLS);

            assertThatThrownBy(() -> DatabaseMigrationCommand.migrate(env::get))
                    .hasStackTraceContaining("run db/bootstrap/01_roles_and_schema.sql first");
        } finally {
            try (Connection admin = admin(adminUrl); Statement sql = admin.createStatement()) {
                sql.execute("DROP DATABASE IF EXISTS " + otherDatabase + " WITH (FORCE)");
            }
        }
    }

    @Test
    void migrationNeedsItsSettings() {
        assertThatThrownBy(() -> DatabaseMigrationCommand.migrate(Map.of("DB_URL", databaseUrl)::get))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("FLYWAY_USER is required for the database migration");
    }

    private static Connection admin(String url) throws SQLException {
        return DriverManager.getConnection(url, System.getenv().getOrDefault("TEST_DB_USERNAME", "consent_test"),
                System.getenv().getOrDefault("TEST_DB_PASSWORD", "consent_test"));
    }
}
