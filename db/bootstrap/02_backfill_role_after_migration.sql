-- DBA step for the data split, AFTER the first deployment has run the Flyway
-- migrations (the tables must exist: grants on tables that do not exist yet
-- would silently grant nothing). Run with the admin:
--
--   psql -v backfill_role=consent_backfill -v db_name=db_of_consent_authorization_<env> \
--        -f db/bootstrap/02_backfill_role_after_migration.sql "<admin conninfo>"
--   ALTER ROLE consent_backfill PASSWORD '<db-backfill password>';
--
-- The backfill role writes only what db/backfill merges, and may create the
-- backfill_stage schema. Drop it after cutover (runbook section 4, step 7).
-- Idempotent.

\set ON_ERROR_STOP on

DO $$
BEGIN
    IF to_regclass('sc_of_consent_authorization.outbox_event') IS NULL
       OR NOT EXISTS (SELECT 1 FROM information_schema.columns
                       WHERE table_schema = 'sc_of_consent_authorization' AND table_name = 'outbox_event'
                         AND column_name = 'status')
       OR to_regclass('sc_of_consent_authorization.consent_requested_accounts') IS NULL THEN
        RAISE EXCEPTION 'sc_of_consent_authorization is not migrated (V5 missing): run the Helm migration Job (helm upgrade --install) first';
    END IF;
END
$$;

SELECT format('CREATE ROLE %I LOGIN', :'backfill_role')
 WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'backfill_role') \gexec
SELECT format('GRANT CONNECT, CREATE ON DATABASE %I TO %I', :'db_name', :'backfill_role') \gexec
SELECT format('GRANT USAGE ON SCHEMA sc_of_consent_authorization TO %I', :'backfill_role') \gexec
SELECT format('GRANT SELECT, INSERT, UPDATE ON TABLE sc_of_consent_authorization.consents, '
              'sc_of_consent_authorization.authorization_code_grants, '
              'sc_of_consent_authorization.internal_token_sessions, '
              'sc_of_consent_authorization.internal_system_secrets TO %I', :'backfill_role') \gexec
SELECT format('GRANT SELECT, INSERT ON TABLE sc_of_consent_authorization.consent_scopes, '
              'sc_of_consent_authorization.consent_accounts, '
              'sc_of_consent_authorization.consent_requested_accounts, '
              'sc_of_consent_authorization.outbox_event TO %I', :'backfill_role') \gexec
