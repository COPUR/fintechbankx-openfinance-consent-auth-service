-- DBA bootstrap, once per environment, BEFORE the first deployment. Run with the
-- RDS-managed admin against db_of_consent_authorization_<env>:
--
--   psql -v owner_role=consent_authorization_owner -v runtime_role=consent_authorization_app \
--        -v db_name=db_of_consent_authorization_<env> -f db/bootstrap/01_roles_and_schema.sql "<admin conninfo>"
--
-- Then set the passwords from the Secrets Manager values (never in this file):
--   ALTER ROLE consent_authorization_owner PASSWORD '<db-migration password>';
--   ALTER ROLE consent_authorization_app   PASSWORD '<db-app password>';
--
-- owner_role    owns sc_of_consent_authorization and runs Flyway (Helm hook Job
--               "migrate", secret <env>/consent-authorization-service/db-migration).
-- runtime_role  the service's pods (secret <env>/consent-authorization-service/db-app):
--               USAGE on the schema plus DML on the service's tables, granted by the
--               Flyway repeatable migration R__runtime_role_grants.sql after every
--               migration, so new tables are covered. No DDL, no Flyway history.
-- Idempotent.

\set ON_ERROR_STOP on

SELECT format('CREATE ROLE %I LOGIN', :'owner_role')
 WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'owner_role') \gexec
SELECT format('CREATE ROLE %I LOGIN', :'runtime_role')
 WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'runtime_role') \gexec

-- RDS: the admin must be able to SET ROLE to the owner to create its schema. On
-- PostgreSQL 16 the creating admin already holds ADMIN on the new role (so it counts
-- as MEMBER) but not SET, so check SET.
SELECT format('GRANT %I TO current_user', :'owner_role')
 WHERE NOT pg_has_role(current_user, :'owner_role', 'SET') \gexec

SELECT format('GRANT CONNECT ON DATABASE %I TO %I, %I', :'db_name', :'owner_role', :'runtime_role') \gexec
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
SELECT format('CREATE SCHEMA IF NOT EXISTS sc_of_consent_authorization AUTHORIZATION %I', :'owner_role') \gexec
-- The runtime role gets nothing else here: R__runtime_role_grants.sql grants USAGE and
-- table DML once the tables exist.
