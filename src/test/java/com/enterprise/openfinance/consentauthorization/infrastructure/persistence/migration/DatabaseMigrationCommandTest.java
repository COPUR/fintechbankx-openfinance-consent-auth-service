package com.enterprise.openfinance.consentauthorization.infrastructure.persistence.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatabaseMigrationCommandTest {

    @Test
    void configuresTheOwnedSchemaAndTheRuntimeRolePlaceholder() {
        Flyway flyway = DatabaseMigrationCommand.configure(Map.of("DB_URL", "jdbc:postgresql://db.invalid:5432/x",
                "FLYWAY_USER", "consent_authorization_owner", "FLYWAY_PASSWORD", "from-secret",
                "DB_RUNTIME_ROLE", "consent_authorization_app")::get);

        assertThat(flyway.getConfiguration().getSchemas()).containsExactly("sc_of_consent_authorization");
        assertThat(flyway.getConfiguration().isCreateSchemas()).isFalse();
        assertThat(flyway.getConfiguration().getPlaceholders()).containsEntry("runtime_role", "consent_authorization_app");
    }

    @Test
    void defaultsTheRuntimeRoleAndRequiresUrlUserAndPassword() {
        Flyway flyway = DatabaseMigrationCommand.configure(Map.of("DB_URL", "jdbc:postgresql://db.invalid:5432/x",
                "FLYWAY_USER", "owner", "FLYWAY_PASSWORD", "p")::get);
        assertThat(flyway.getConfiguration().getPlaceholders()).containsEntry("runtime_role", "consent_authorization_app");

        assertThatThrownBy(() -> DatabaseMigrationCommand.configure(Map.<String, String>of()::get))
                .isInstanceOf(IllegalStateException.class).hasMessage("DB_URL is required for the database migration");
        assertThatThrownBy(() -> DatabaseMigrationCommand.configure(Map.of("DB_URL", "u", "FLYWAY_USER", "o")::get))
                .isInstanceOf(IllegalStateException.class).hasMessage("FLYWAY_PASSWORD is required for the database migration");
    }

    @Test
    void withTheChartsCaBundleTheOwnerConnectionMustVerifyTlsAgainstIt() {
        String bundle = "/etc/fintechbankx/rds-ca/global-bundle.pem";
        String verified = "jdbc:postgresql://aurora:5432/x?sslmode=verify-full&sslrootcert=" + bundle;

        Flyway flyway = DatabaseMigrationCommand.configure(Map.of("DB_URL", verified,
                "FLYWAY_USER", "owner", "FLYWAY_PASSWORD", "p", "DATABASE_CA_BUNDLE", bundle)::get);
        assertThat(flyway.getConfiguration().getSchemas()).containsExactly("sc_of_consent_authorization");

        assertThatThrownBy(() -> DatabaseMigrationCommand.configure(Map.of("DB_URL", verified + "&sslmode=disable",
                "FLYWAY_USER", "owner", "FLYWAY_PASSWORD", "p", "DATABASE_CA_BUNDLE", bundle)::get))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("DB_URL must be jdbc:postgresql://")
                .hasMessageContaining("sslmode=disable is not verify-full");
        assertThatThrownBy(() -> DatabaseMigrationCommand.configure(Map.of(
                "DB_URL", verified + "&sslfactory=org.postgresql.ssl.NonValidatingFactory",
                "FLYWAY_USER", "owner", "FLYWAY_PASSWORD", "p", "DATABASE_CA_BUNDLE", bundle)::get))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sslfactory is refused");
    }

    @Test
    void withNoSettingAtAllTheOwnerConnectionMustVerifyTls() {
        // Guardrail 4a single form: on by default, without DATABASE_CA_BUNDLE or any marker;
        // the default bundle path is the one the chart mounts.
        assertThatThrownBy(() -> DatabaseMigrationCommand.configure(Map.of(
                "DB_URL", "jdbc:postgresql://aurora:5432/x?sslmode=require",
                "FLYWAY_USER", "owner", "FLYWAY_PASSWORD", "p")::get))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("DB_URL must be jdbc:postgresql://")
                .hasMessageContaining("sslmode=require is not verify-full");
        Flyway flyway = DatabaseMigrationCommand.configure(Map.of(
                "DB_URL", "jdbc:postgresql://aurora:5432/x?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem",
                "FLYWAY_USER", "owner", "FLYWAY_PASSWORD", "p")::get);
        assertThat(flyway.getConfiguration().getSchemas()).containsExactly("sc_of_consent_authorization");
    }

    @Test
    void onlyAnExplicitFalseSwitchesTheCheckOff() {
        // FINTECHBANKX_TLS_ENFORCE is fintechbankx.tls.enforce as an environment variable; the
        // chart refuses it, so only tests and local runs set it.
        Flyway flyway = DatabaseMigrationCommand.configure(Map.of("DB_URL", "jdbc:postgresql://localhost:5432/x",
                "FLYWAY_USER", "owner", "FLYWAY_PASSWORD", "p", "FINTECHBANKX_TLS_ENFORCE", "false")::get);
        assertThat(flyway.getConfiguration().getSchemas()).containsExactly("sc_of_consent_authorization");
        for (String value : new String[] {"true", "", "no", "0", "flase"}) {
            assertThatThrownBy(() -> DatabaseMigrationCommand.configure(Map.of("DB_URL", "jdbc:postgresql://localhost:5432/x",
                    "FLYWAY_USER", "owner", "FLYWAY_PASSWORD", "p", "FINTECHBANKX_TLS_ENFORCE", value)::get))
                    .as(value).isInstanceOf(IllegalStateException.class)
                    .hasMessageStartingWith("DB_URL must be jdbc:postgresql://");
        }
    }

    @Test
    void withTheDeploymentMarkerTheCaBundleIsRequired() {
        // Round 8: the chart renders FBX_DEPLOYED=true on the migration Job; without
        // DATABASE_CA_BUNDLE the TLS check of DB_URL would be skipped.
        assertThatThrownBy(() -> DatabaseMigrationCommand.configure(Map.of(
                "DB_URL", "jdbc:postgresql://aurora:5432/x?sslmode=require",
                "FLYWAY_USER", "owner", "FLYWAY_PASSWORD", "p", "FBX_DEPLOYED", "true")::get))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("DATABASE_CA_BUNDLE is required when FBX_DEPLOYED is set");
    }
}
