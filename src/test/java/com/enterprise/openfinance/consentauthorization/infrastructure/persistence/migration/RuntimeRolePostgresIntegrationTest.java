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
    void declaredPaymentControlsCannotBeChangedByTheRuntimeRole() throws SQLException {
        Map<String, String> env = Map.of("DB_URL", databaseUrl, "FLYWAY_USER", OWNER, "FLYWAY_PASSWORD", OWNER_SECRET,
                "DB_RUNTIME_ROLE", RUNTIME, "FINTECHBANKX_TLS_ENFORCE", NO_TLS);
        DatabaseMigrationCommand.migrate(env::get);

        try (Connection runtime = DriverManager.getConnection(databaseUrl, RUNTIME, RUNTIME_SECRET);
             Statement sql = runtime.createStatement()) {
            sql.execute("SET search_path = " + SCHEMA);
            // As the service writes them: the VRP consent and its limits in one transaction.
            runtime.setAutoCommit(false);
            sql.execute("INSERT INTO consents (consent_id, customer_id, participant_id, purpose, status, created_at, expires_at, "
                    + "vrp_maximum_individual_amount, vrp_currency, vrp_valid_from, vrp_valid_to) "
                    + "VALUES ('CONSENT-VRP', 'CUST-RT', 'TPP-RT', 'VRP', 'PENDING', now(), now() + interval '30 days', "
                    + "100.00, 'AED', now(), now() + interval '30 days')");
            sql.execute("INSERT INTO consent_vrp_periodic_limits (consent_id, period_type, period_alignment, amount) "
                    + "VALUES ('CONSENT-VRP', 'MONTH', 'CALENDAR', 500.00)");
            runtime.commit();
            runtime.setAutoCommit(true);

            sql.execute("UPDATE consents SET status = 'AUTHORIZED', authorized_at = now() WHERE consent_id = 'CONSENT-VRP'");
            assertThatThrownBy(() -> sql.execute(
                    "UPDATE consents SET vrp_maximum_individual_amount = 100000.00 WHERE consent_id = 'CONSENT-VRP'"))
                    .as("raising the maximum per payment")
                    .isInstanceOf(SQLException.class).hasMessageContaining("fixed from creation");
            assertThatThrownBy(() -> sql.execute(
                    "UPDATE consents SET vrp_valid_to = now() + interval '300 days' WHERE consent_id = 'CONSENT-VRP'"))
                    .as("extending the validity")
                    .isInstanceOf(SQLException.class).hasMessageContaining("fixed from creation");
            assertThatThrownBy(() -> sql.execute(
                    "UPDATE consent_vrp_periodic_limits SET amount = 999999.00 WHERE consent_id = 'CONSENT-VRP'"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> sql.execute("DELETE FROM consent_vrp_periodic_limits WHERE consent_id = 'CONSENT-VRP'"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> sql.execute("INSERT INTO consent_vrp_periodic_limits (consent_id, period_type, "
                    + "period_alignment, amount) VALUES ('CONSENT-VRP', 'YEAR', 'CALENDAR', 9000.00)"))
                    .as("adding a limit to an existing consent")
                    .isInstanceOf(SQLException.class).hasMessageContaining("fixed from creation");
            assertThatThrownBy(() -> sql.execute("DELETE FROM consents WHERE consent_id = 'CONSENT-VRP'"))
                    .as("deleting the consent to re-insert it with other controls")
                    .isInstanceOf(SQLException.class).hasMessageContaining("permission denied");

            // Planting a consent that is already authorised (with any controls) and has no event.
            for (String planted : new String[] {
                    "'AUTHORIZED', now(), NULL", "'PENDING', now(), NULL", "'REVOKED', NULL, now()"}) {
                assertThatThrownBy(() -> sql.execute("INSERT INTO consents (consent_id, customer_id, participant_id, purpose, "
                        + "status, authorized_at, revoked_at, created_at, expires_at, bulk_file_hash, bulk_file_type, "
                        + "bulk_transaction_count, bulk_control_sum, bulk_currency) VALUES ('CONSENT-PLANTED', 'CUST-RT', "
                        + "'TPP-RT', 'Bulk', " + planted + ", now(), now() + interval '1 day', repeat('c', 64), 'CSV', "
                        + "99999, 99999999.00, 'AED')"))
                        .as(planted)
                        .isInstanceOf(SQLException.class).hasMessageContaining("must be created PENDING");
            }

            // Touching the consent row in the same transaction does not make it "new" again.
            runtime.setAutoCommit(false);
            sql.execute("UPDATE consents SET status = status WHERE consent_id = 'CONSENT-VRP'");
            assertThatThrownBy(() -> sql.execute("INSERT INTO consent_vrp_periodic_limits (consent_id, period_type, "
                    + "period_alignment, amount) VALUES ('CONSENT-VRP', 'YEAR', 'CALENDAR', 9000.00)"))
                    .as("adding a limit after updating the consent in the same transaction")
                    .isInstanceOf(SQLException.class).hasMessageContaining("fixed from creation");
            runtime.rollback();

            // A temporary table named consents does not stand in for the real one.
            sql.execute("CREATE TEMP TABLE consents (consent_id VARCHAR(80), vrp_maximum_individual_amount NUMERIC, "
                    + "created_xact_id xid8)");
            sql.execute("INSERT INTO pg_temp.consents VALUES ('CONSENT-VRP', 1, pg_current_xact_id())");
            assertThatThrownBy(() -> sql.execute("INSERT INTO " + SCHEMA + ".consent_vrp_periodic_limits (consent_id, "
                    + "period_type, period_alignment, amount) VALUES ('CONSENT-VRP', 'YEAR', 'CALENDAR', 9000.00)"))
                    .as("a limit checked against a temporary consents table")
                    .isInstanceOf(SQLException.class).hasMessageContaining("fixed from creation");
            runtime.rollback();
            runtime.setAutoCommit(true);

            sql.execute("INSERT INTO consents (consent_id, customer_id, participant_id, purpose, status, created_at, expires_at, "
                    + "bulk_file_hash, bulk_file_type, bulk_transaction_count, bulk_control_sum, bulk_currency) "
                    + "VALUES ('CONSENT-BULK', 'CUST-RT', 'TPP-RT', 'Bulk', 'PENDING', now(), now() + interval '1 day', "
                    + "repeat('a', 64), 'CSV', 3, 300.00, 'AED')");
            assertThatThrownBy(() -> sql.execute(
                    "UPDATE consents SET bulk_file_hash = repeat('b', 64) WHERE consent_id = 'CONSENT-BULK'"))
                    .as("swapping the bulk file hash")
                    .isInstanceOf(SQLException.class).hasMessageContaining("fixed from creation");
            // Renaming a consent (no child rows, so no foreign key stops it) so a new one can take its id and other controls.
            assertThatThrownBy(() -> sql.execute(
                    "UPDATE consents SET consent_id = 'CONSENT-BULK-OLD', status = 'REVOKED' WHERE consent_id = 'CONSENT-BULK'"))
                    .as("renaming a consent")
                    .isInstanceOf(SQLException.class).hasMessageContaining("never change");
            for (String keyChange : new String[] {"customer_id = 'CUST-OTHER'", "participant_id = 'TPP-OTHER'"}) {
                assertThatThrownBy(() -> sql.execute("UPDATE consents SET " + keyChange + " WHERE consent_id = 'CONSENT-BULK'"))
                        .as(keyChange)
                        .isInstanceOf(SQLException.class).hasMessageContaining("never change");
            }
        }
        // Not even the owner (migration) role can change them; deleting the whole consent still cascades.
        try (Connection owner = DriverManager.getConnection(databaseUrl, OWNER, OWNER_SECRET);
             Statement sql = owner.createStatement()) {
            sql.execute("SET search_path = " + SCHEMA);
            assertThatThrownBy(() -> sql.execute(
                    "UPDATE consent_vrp_periodic_limits SET amount = 999999.00 WHERE consent_id = 'CONSENT-VRP'"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("fixed from creation");
            assertThatThrownBy(() -> sql.execute("DELETE FROM consent_vrp_periodic_limits WHERE consent_id = 'CONSENT-VRP'"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("fixed from creation");
            for (String table : new String[] {"consent_vrp_periodic_limits", "consents CASCADE"}) {
                assertThatThrownBy(() -> sql.execute("TRUNCATE TABLE " + table))
                        .as("TRUNCATE " + table)
                        .isInstanceOf(SQLException.class).hasMessageContaining("TRUNCATE of");
            }
            sql.execute("DELETE FROM consents WHERE consent_id = 'CONSENT-VRP'");
            ResultSet left = sql.executeQuery("SELECT count(*) FROM consent_vrp_periodic_limits WHERE consent_id = 'CONSENT-VRP'");
            left.next();
            assertThat(left.getInt(1)).isZero();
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
                System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
    }
}
