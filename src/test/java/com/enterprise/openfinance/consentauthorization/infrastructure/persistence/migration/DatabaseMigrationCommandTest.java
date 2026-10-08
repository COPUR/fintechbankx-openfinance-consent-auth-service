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
}
