package com.enterprise.openfinance.consentauthorization.infrastructure.persistence.migration;

import com.enterprise.openfinance.consentauthorization.infrastructure.config.JdbcTlsUrlPolicy;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;

import java.util.Map;
import java.util.function.Function;

/**
 * Applies the Flyway migrations as the schema OWNER role and exits; run by the
 * Helm pre-install/pre-upgrade hook Job ("migrate") before the new pods roll out:
 * <pre>java -cp "BOOT-INF/classes:BOOT-INF/lib/*" ...DatabaseMigrationCommand</pre>
 * Environment: DB_URL, FLYWAY_USER, FLYWAY_PASSWORD (secret &lt;env&gt;/&lt;slug&gt;/db-migration)
 * and DB_RUNTIME_ROLE (the DML-only role the repeatable grant migration targets).
 * When DATABASE_CA_BUNDLE is set (the chart sets it to the mounted RDS CA bundle),
 * DB_URL must pass {@link JdbcTlsUrlPolicy}: exactly one sslmode=verify-full and
 * exactly one sslrootcert equal to that path. With the chart-owned marker FBX_DEPLOYED,
 * DATABASE_CA_BUNDLE is required.
 * The runtime container never receives the owner credential and runs with
 * spring.flyway.enabled=false.
 */
public final class DatabaseMigrationCommand {

    public static final String SCHEMA = "sc_of_consent_authorization";
    static final String DEFAULT_RUNTIME_ROLE = "consent_authorization_app";
    /** Chart-owned deployment marker; with it the TLS check of DB_URL cannot be skipped. */
    static final String DEPLOYED_MARKER = "FBX_DEPLOYED";

    private DatabaseMigrationCommand() {
    }

    public static void main(String[] args) {
        MigrateResult result = migrate(System::getenv);
        System.out.println(result.migrationsExecuted == 0
                ? "Schema " + SCHEMA + " is up to date"
                : "Flyway applied " + result.migrationsExecuted + " migration(s); schema " + SCHEMA
                        + " is at version " + result.targetSchemaVersion);
    }

    /** Runs the migrations with settings read through {@code env}. */
    public static MigrateResult migrate(Function<String, String> env) {
        return configure(env).migrate();
    }

    static Flyway configure(Function<String, String> env) {
        String url = required(env, "DB_URL");
        String user = required(env, "FLYWAY_USER");
        String password = required(env, "FLYWAY_PASSWORD");
        String caBundle = env.apply("DATABASE_CA_BUNDLE");
        if (caBundle != null && !caBundle.isBlank()) {
            JdbcTlsUrlPolicy.requireVerifiedTls("DB_URL", url, caBundle);
        } else if (env.apply(DEPLOYED_MARKER) != null) {
            throw new IllegalStateException("DATABASE_CA_BUNDLE is required when " + DEPLOYED_MARKER
                    + " is set (chart-rendered migration Job): DB_URL must verify TLS against the mounted RDS CA bundle");
        }
        String runtimeRole = env.apply("DB_RUNTIME_ROLE");
        if (runtimeRole == null || runtimeRole.isBlank()) {
            runtimeRole = DEFAULT_RUNTIME_ROLE;
        }
        return Flyway.configure()
                .dataSource(url, user, password)
                .schemas(SCHEMA)
                .defaultSchema(SCHEMA)
                .createSchemas(false) // the DBA bootstrap creates the schema owned by the migration role
                .locations("classpath:db/migration")
                .placeholders(Map.of("runtime_role", runtimeRole))
                .load();
    }

    private static String required(Function<String, String> env, String name) {
        String value = env.apply(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required for the database migration");
        }
        return value;
    }
}
