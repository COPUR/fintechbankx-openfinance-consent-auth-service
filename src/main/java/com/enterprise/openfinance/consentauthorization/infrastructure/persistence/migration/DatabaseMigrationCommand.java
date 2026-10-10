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
 * DB_URL must pass {@link JdbcTlsUrlPolicy}: exactly one sslmode=verify-full and exactly
 * one sslrootcert equal to DATABASE_CA_BUNDLE (the chart sets it to the mounted RDS CA
 * bundle; default /etc/fintechbankx/rds-ca/global-bundle.pem). The check is on by default
 * (guardrail 4a); only FINTECHBANKX_TLS_ENFORCE=false, the environment form of
 * fintechbankx.tls.enforce, which tests and local runs set and the chart refuses, skips it.
 * The runtime container never receives the owner credential and runs with
 * spring.flyway.enabled=false.
 */
public final class DatabaseMigrationCommand {

    public static final String SCHEMA = "sc_of_consent_authorization";
    static final String DEFAULT_RUNTIME_ROLE = "consent_authorization_app";
    /** fintechbankx.tls.enforce as an environment variable; only "false" switches the check off. */
    static final String ENFORCE_VARIABLE = "FINTECHBANKX_TLS_ENFORCE";
    static final String DEFAULT_CA_BUNDLE = "/etc/fintechbankx/rds-ca/global-bundle.pem";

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
        if (enforced(env)) {
            String caBundle = env.apply("DATABASE_CA_BUNDLE");
            JdbcTlsUrlPolicy.requireVerifiedTls("DB_URL", url,
                    caBundle == null || caBundle.isBlank() ? DEFAULT_CA_BUNDLE : caBundle);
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

    /** On unless FINTECHBANKX_TLS_ENFORCE is "false"; any other value, or none, keeps it on. */
    static boolean enforced(Function<String, String> env) {
        String value = env.apply(ENFORCE_VARIABLE);
        return value == null || !value.trim().equalsIgnoreCase("false");
    }

    private static String required(Function<String, String> env, String name) {
        String value = env.apply(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required for the database migration");
        }
        return value;
    }
}
