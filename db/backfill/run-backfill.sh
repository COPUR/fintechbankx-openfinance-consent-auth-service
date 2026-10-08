#!/usr/bin/env bash
# Copies consent data from the monolith database (schema consent_authorization)
# into svc-of-consent-authorization's own database (schema
# sc_of_consent_authorization), enqueues one current-state event per migrated
# consent and reconciles the two. Re-runnable: changed rows are UPSERTed.
#
#   db/backfill/run-backfill.sh <monolith-conninfo> <consent-service-conninfo>
#
# Example conninfo: "host=elms-db dbname=elms user=readonly sslmode=require".
# Passwords come from PGPASSWORD or ~/.pgpass, never from arguments.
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

echo "Exporting consent_authorization from the monolith (read-only snapshot)..."
run "$source_db" <<SQL
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
\copy (SELECT consent_id, customer_id, participant_id, purpose, status, created_at, expires_at, authorized_at, revoked_at, revocation_reason, version FROM consent_authorization.consents ORDER BY consent_id) TO '$work/consents.csv' WITH (FORMAT csv, HEADER true)
\copy (SELECT consent_id, scope FROM consent_authorization.consent_scopes ORDER BY consent_id, scope) TO '$work/consent_scopes.csv' WITH (FORMAT csv, HEADER true)
\copy (SELECT code, client_id, redirect_uri, scope, consent_id, code_challenge, code_challenge_method, issued_at, expires_at, consumed, consumed_at, version FROM consent_authorization.authorization_code_grants WHERE expires_at > now() ORDER BY code) TO '$work/authorization_code_grants.csv' WITH (FORMAT csv, HEADER true)
\copy (SELECT jti, subject, issued_at, expires_at, active, revoked_at, version FROM consent_authorization.internal_token_sessions WHERE expires_at > now() ORDER BY jti) TO '$work/internal_token_sessions.csv' WITH (FORMAT csv, HEADER true)
\copy (SELECT id, secret_key, masked_value, secret_hash, hash_salt, classification, version_number, created_at, updated_at FROM consent_authorization.internal_system_secrets ORDER BY secret_key) TO '$work/internal_system_secrets.csv' WITH (FORMAT csv, HEADER true)
COMMIT;
SQL

echo "Staging and merging into sc_of_consent_authorization..."
run "$target_db" -f "$here/01_create_stage_tables.sql"
run "$target_db" <<SQL
\copy backfill_stage.consents FROM '$work/consents.csv' WITH (FORMAT csv, HEADER true)
\copy backfill_stage.consent_scopes FROM '$work/consent_scopes.csv' WITH (FORMAT csv, HEADER true)
\copy backfill_stage.authorization_code_grants FROM '$work/authorization_code_grants.csv' WITH (FORMAT csv, HEADER true)
\copy backfill_stage.internal_token_sessions FROM '$work/internal_token_sessions.csv' WITH (FORMAT csv, HEADER true)
\copy backfill_stage.internal_system_secrets FROM '$work/internal_system_secrets.csv' WITH (FORMAT csv, HEADER true)
SQL
run "$target_db" -f "$here/02_transform_into_consent_service.sql"

echo "Reconciling..."
report="$(psql -X -q -At -v ON_ERROR_STOP=1 "$target_db" -f "$here/03_reconcile.sql")"
monolith_figures="$(echo "$report" | sed -n '1p' | cut -d'|' -f2-)"
service_figures="$(echo "$report" | sed -n '2p' | cut -d'|' -f2-)"
invariant_breaks="$(echo "$report" | sed -n '3,$p')"

echo "monolith        consents|authorized|fingerprint: $monolith_figures"
echo "consent service consents|authorized|fingerprint: $service_figures"
if [ "$monolith_figures" != "$service_figures" ]; then
  echo "RECONCILIATION FAILED: consent sets differ" >&2
  exit 1
fi
if [ -n "$invariant_breaks" ]; then
  echo "RECONCILIATION FAILED: invariant breaks:" >&2
  echo "$invariant_breaks" >&2
  exit 1
fi

run "$target_db" -c "DROP SCHEMA backfill_stage CASCADE"
echo "Backfill reconciled."
