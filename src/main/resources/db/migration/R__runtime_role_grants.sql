-- Least privilege for the runtime role (placeholder runtime_role, Flyway
-- placeholder DB_RUNTIME_ROLE / spring.flyway.placeholders.runtime_role).
-- Flyway runs as the schema OWNER (migration role), so every table below is owned
-- by it; the runtime role gets USAGE on the schema and DML on the service's own
-- tables only (no DELETE on consents, insert and read only on
-- consent_vrp_periodic_limits): no DDL, no
-- flyway_schema_history, nothing in backfill_stage.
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
    -- consents: no DELETE. The service never deletes a consent, and a delete and
    -- re-insert would replace its declared payment controls without an event (V11).
    EXECUTE format('GRANT SELECT, INSERT, UPDATE ON TABLE consents TO %I', runtime_role);
    EXECUTE format('REVOKE DELETE ON TABLE consents FROM %I', runtime_role);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE '
                   'consent_scopes, consent_accounts, consent_requested_accounts, '
                   'authorization_code_grants, internal_token_sessions, internal_system_secrets, '
                   'outbox_event, dpop_proof_jti TO %I', runtime_role);
    -- Periodic limits are written once with a new VRP consent and never changed
    -- (V10, V11): no UPDATE or DELETE, also revoked where an earlier version granted them.
    EXECUTE format('GRANT SELECT, INSERT ON TABLE consent_vrp_periodic_limits TO %I', runtime_role);
    EXECUTE format('REVOKE UPDATE, DELETE ON TABLE consent_vrp_periodic_limits FROM %I', runtime_role);
    -- The runtime role only ever creates a consent in its initial state (Consent.create:
    -- PENDING, not authorised or revoked); authorization and revocation are UPDATEs the
    -- service publishes. So an INSERT by the runtime role in any other state is refused,
    -- and a consent cannot be planted already AUTHORIZED, with any controls, without an
    -- event. Other roles (owner, backfill) are not affected: the backfill inserts migrated
    -- consents in their monolith state.
    EXECUTE format($fn$
        CREATE OR REPLACE FUNCTION refuse_runtime_consent_insert_past_initial() RETURNS trigger
            LANGUAGE plpgsql SET search_path = %I, pg_temp AS $body$
        BEGIN
            IF current_user = %L
               AND (NEW.status <> 'PENDING' OR NEW.authorized_at IS NOT NULL OR NEW.revoked_at IS NOT NULL
                    OR NEW.revocation_reason IS NOT NULL) THEN
                RAISE EXCEPTION 'consent %% must be created PENDING', NEW.consent_id
                    USING ERRCODE = 'insufficient_privilege';
            END IF;
            RETURN NEW;
        END
        $body$
    $fn$, current_schema(), runtime_role);
    EXECUTE 'DROP TRIGGER IF EXISTS trg_runtime_consent_insert_initial ON consents';
    EXECUTE 'CREATE TRIGGER trg_runtime_consent_insert_initial BEFORE INSERT ON consents '
            'FOR EACH ROW EXECUTE FUNCTION refuse_runtime_consent_insert_past_initial()';
END
$$;
