#!/usr/bin/env bash
# Copies consent data from the monolith database (schema consent_authorization)
# into svc-of-consent-authorization's own database (schema
# sc_of_consent_authorization), enqueues one current-state event per migrated
# consent and reconciles the two. Re-runnable: newer monolith rows are merged,
# equal versions are never overwritten and terminal states never move back.
#
#   db/backfill/run-backfill.sh <monolith-conninfo> <consent-service-conninfo>
#
# Example conninfo: "host=elms-db dbname=elms user=readonly sslmode=require".
# Passwords come from PGPASSWORD or ~/.pgpass, never from arguments.
#
# Account bindings live in the data services' MongoDB, not in the monolith's
# PostgreSQL. Set MONGO_URI (read-only user; see export_mongo_bindings.py for
# MONGO_BINDING_SOURCES), or BACKFILL_BINDINGS_CSV to a file that script wrote.
# Without either the run stops: consents would migrate with no account access.
#
# Prerequisites: the service has been deployed once (Flyway migrated the schema)
# and db/bootstrap/02_backfill_role_after_migration.sql granted the backfill role.
# Exit 1 on any reconciliation finding of kind "fail" (03_reconcile.sql).
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "usage: $0 <monolith-conninfo> <consent-service-conninfo>" >&2
  exit 2
fi

source_db="$1"
target_db="$2"
here="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

run() { psql -X -q -v ON_ERROR_STOP=1 "$@"; }

echo "Preflight: target schema migrated and writable by this role..."
preflight="$(psql -X -q -At -v ON_ERROR_STOP=1 "$target_db" <<'SQL'
SELECT CASE
  WHEN to_regclass('sc_of_consent_authorization.consent_requested_accounts') IS NULL
       OR NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'sc_of_consent_authorization'
                        AND table_name = 'outbox_event' AND column_name = 'status')
    THEN 'schema sc_of_consent_authorization is not migrated (V5): deploy the service first'
  WHEN NOT (has_table_privilege('sc_of_consent_authorization.consents', 'INSERT, UPDATE')
            AND has_table_privilege('sc_of_consent_authorization.consent_accounts', 'INSERT')
            AND has_table_privilege('sc_of_consent_authorization.outbox_event', 'INSERT')
            AND has_database_privilege(current_database(), 'CREATE'))
    THEN 'role ' || current_user || ' lacks the backfill grants: run db/bootstrap/02_backfill_role_after_migration.sql'
  ELSE 'ok'
END;
SQL
)"
if [ "$preflight" != "ok" ]; then
  echo "PREFLIGHT FAILED: $preflight" >&2
  exit 1
fi

echo "Exporting consent_authorization from the monolith (read-only snapshot)..."
run "$source_db" <<SQL
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
\copy (SELECT consent_id, customer_id, participant_id, purpose, status, created_at, expires_at, authorized_at, revoked_at, revocation_reason, version FROM consent_authorization.consents ORDER BY consent_id) TO '$work/consents.csv' WITH (FORMAT csv, HEADER true)
\copy (SELECT DISTINCT consent_id, upper(regexp_replace(scope, '[^A-Za-z0-9]', '', 'g')) AS scope FROM consent_authorization.consent_scopes ORDER BY 1, 2) TO '$work/consent_scopes.csv' WITH (FORMAT csv, HEADER true)
\copy (SELECT code, client_id, redirect_uri, scope, consent_id, code_challenge, code_challenge_method, issued_at, expires_at, consumed, consumed_at, version FROM consent_authorization.authorization_code_grants WHERE expires_at > now() ORDER BY code) TO '$work/authorization_code_grants.csv' WITH (FORMAT csv, HEADER true)
\copy (SELECT jti, subject, issued_at, expires_at, active, revoked_at, version FROM consent_authorization.internal_token_sessions WHERE expires_at > now() ORDER BY jti) TO '$work/internal_token_sessions.csv' WITH (FORMAT csv, HEADER true)
\copy (SELECT id, secret_key, masked_value, secret_hash, hash_salt, classification, version_number, created_at, updated_at FROM consent_authorization.internal_system_secrets ORDER BY secret_key) TO '$work/internal_system_secrets.csv' WITH (FORMAT csv, HEADER true)
COMMIT;
SQL

if [ -n "${BACKFILL_BINDINGS_CSV:-}" ]; then
  echo "Using account bindings from $BACKFILL_BINDINGS_CSV"
  cp "$BACKFILL_BINDINGS_CSV" "$work/consent_account_bindings.csv"
elif [ -n "${MONGO_URI:-}" ]; then
  echo "Exporting account bindings from the data services' MongoDB (read-only)..."
  python3 "$here/export_mongo_bindings.py" "$work/consent_account_bindings.csv"
else
  echo "MONGO_URI (or BACKFILL_BINDINGS_CSV) is required: account bindings live in MongoDB" >&2
  exit 2
fi

echo "Staging and merging into sc_of_consent_authorization..."
run "$target_db" -f "$here/01_create_stage_tables.sql"
run "$target_db" <<SQL
\copy backfill_stage.consents FROM '$work/consents.csv' WITH (FORMAT csv, HEADER true)
\copy backfill_stage.consent_scopes FROM '$work/consent_scopes.csv' WITH (FORMAT csv, HEADER true)
\copy backfill_stage.authorization_code_grants FROM '$work/authorization_code_grants.csv' WITH (FORMAT csv, HEADER true)
\copy backfill_stage.internal_token_sessions FROM '$work/internal_token_sessions.csv' WITH (FORMAT csv, HEADER true)
\copy backfill_stage.internal_system_secrets FROM '$work/internal_system_secrets.csv' WITH (FORMAT csv, HEADER true)
\copy backfill_stage.consent_account_bindings FROM '$work/consent_account_bindings.csv' WITH (FORMAT csv, HEADER true)
SQL
run "$target_db" -f "$here/02_transform_into_consent_service.sql"

"$here/reconcile.sh" "$target_db"
