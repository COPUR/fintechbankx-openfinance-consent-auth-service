-- Least privilege for the runtime role (placeholder runtime_role, Flyway
-- placeholder DB_RUNTIME_ROLE / spring.flyway.placeholders.runtime_role).
-- Flyway runs as the schema OWNER (migration role), so every table below is owned
-- by it; the runtime role gets USAGE on the schema and DML on the service's own
-- tables only: no DDL, no flyway_schema_history, nothing in backfill_stage.
-- Repeatable: Flyway re-applies it whenever this file changes, after the
-- versioned migrations. A migration that adds a table MUST add it here
-- (scripts/migration/verify-backfill.sh fails on any table the runtime role
-- cannot write).
-- When the runtime role is the migrating user (local development, single-role
-- test databases) there is nothing to grant.
DO $$
DECLARE
    runtime_role CONSTANT TEXT := '${runtime_role}';
BEGIN
    IF runtime_role = current_user THEN
        RETURN;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = runtime_role) THEN
        RAISE EXCEPTION 'runtime role % does not exist: run db/bootstrap/01_roles_and_schema.sql first', runtime_role;
    END IF;
    EXECUTE format('GRANT USAGE ON SCHEMA %I TO %I', current_schema(), runtime_role);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE '
                   'consents, consent_scopes, consent_accounts, consent_requested_accounts, '
                   'authorization_code_grants, internal_token_sessions, internal_system_secrets, '
                   'outbox_event, dpop_proof_jti TO %I', runtime_role);
END
$$;
