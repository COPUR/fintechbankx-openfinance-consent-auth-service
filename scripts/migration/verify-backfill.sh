#!/usr/bin/env bash
# Rehearses the monolith -> svc-of-consent-authorization data split end to end
# on a scratch PostgreSQL: builds a monolith-shaped source (schema
# consent_authorization), applies this service's Flyway migrations to a separate
# database, runs db/backfill/run-backfill.sh twice (the second run must change
# nothing), then changes rows in the monolith and runs it a third time (the
# changes must be UPSERTed and the new status must get exactly one new event).
#
# Needs psql and a role that can create databases, via the usual PG* env vars
# (PGHOST, PGPORT, PGUSER, PGPASSWORD). Used by the deployability data-split job.
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
src_db="elms_consent_backfill_source"
dst_db="of_consent_backfill_target"
schema="sc_of_consent_authorization"

psql_q() { psql -X -q -v ON_ERROR_STOP=1 "$@"; }

for db in "$src_db" "$dst_db"; do
  psql_q -d postgres -c "DROP DATABASE IF EXISTS $db" -c "CREATE DATABASE $db"
done

psql_q -d "$src_db" -f "$root/db/backfill/test/monolith_fixture.sql"

psql_q -d "$dst_db" -c "CREATE SCHEMA $schema"
for migration in "$root"/src/main/resources/db/migration/V*.sql; do
  PGOPTIONS="-c search_path=$schema" psql_q -d "$dst_db" -f "$migration"
done

check() {
  local label="$1" sql="$2" expected="$3" actual
  actual="$(psql -X -At -d "$dst_db" -c "SET search_path = $schema" -c "$sql" | sed '1{/^SET$/d}')"
  if [ "$actual" != "$expected" ]; then
    echo "FAIL $label: expected '$expected', got '$actual'" >&2
    exit 1
  fi
  echo "ok   $label"
}

backfill() {
  echo "--- backfill run $1"
  "$root/db/backfill/run-backfill.sh" "dbname=$src_db" "dbname=$dst_db"
}

initial_state_checks() {
  check "all consents copied with status and version" \
    "SELECT string_agg(consent_id || ':' || status || ':' || version, ',' ORDER BY consent_id) FROM consents" \
    "CONS-AUTHORIZED:AUTHORIZED:1,CONS-EXPIRED:EXPIRED:2,CONS-PENDING:PENDING:0,CONS-REVOKED:REVOKED:2"
  check "scopes copied" "SELECT count(*) FROM consent_scopes" "6"
  check "only unconsumed, unexpired codes copied" \
    "SELECT string_agg(code, ',' ORDER BY code) FROM authorization_code_grants" "code-to-consume,code-usable"
  check "only active, unexpired sessions copied" \
    "SELECT string_agg(jti, ',' ORDER BY jti) FROM internal_token_sessions" "jti-active"
  check "secret metadata copied" \
    "SELECT secret_key || ':' || version_number FROM internal_system_secrets" "partner-api:1"
  check "one current-state event per consent, topic by status" \
    "SELECT string_agg(aggregate_id || '>' || topic, ',' ORDER BY aggregate_id) FROM outbox_event" \
    "CONS-AUTHORIZED>evt.of.consent.authorized.v1,CONS-EXPIRED>evt.of.consent.expired.v1,CONS-PENDING>evt.of.consent.created.v1,CONS-REVOKED>evt.of.consent.revoked.v1"
}

backfill 1
initial_state_checks
check "deterministic event id" \
  "SELECT count(*) FROM outbox_event WHERE event_id = md5('elms-consent-backfill:CONS-REVOKED:REVOKED')::uuid AND aggregate_version = 2" "1"
check "envelope matches the AsyncAPI contract" \
  "SELECT concat_ws('|', payload->>'eventType', payload->>'producer', payload->>'occurredAt', payload->'aggregateVersion', payload->'data'->'scopes', payload->'data'->'accountIds') FROM outbox_event WHERE aggregate_id = 'CONS-AUTHORIZED'" \
  'OpenFinance.Consent.Authorized.v1|svc-of-consent-authorization|2026-09-02T09:05:30.250Z|1|["ReadAccounts", "ReadTransactions"]|[]'
check "envelope keys" \
  "SELECT string_agg(k, ',' ORDER BY k) FROM outbox_event, jsonb_object_keys(payload) k WHERE aggregate_id = 'CONS-PENDING'" \
  "aggregateId,aggregateVersion,causationId,correlationId,data,eventId,eventType,occurredAt,producer"
check "revocation text never published" \
  "SELECT count(*) FROM outbox_event WHERE payload::text LIKE '%Customer request%'" "0"
check "backfill events are marked for the relay" \
  "SELECT count(*) FROM outbox_event WHERE correlation_id NOT LIKE 'backfill:%' OR published_at IS NOT NULL" "0"

backfill 2
initial_state_checks
check "second run enqueues nothing new" "SELECT count(*) FROM outbox_event" "4"

echo "--- monolith keeps changing before cutover"
psql_q -d "$src_db" <<'SQL'
UPDATE consent_authorization.consents
   SET status = 'AUTHORIZED', authorized_at = TIMESTAMPTZ '2026-10-01 10:00:00+00', version = version + 1
 WHERE consent_id = 'CONS-PENDING';
UPDATE consent_authorization.authorization_code_grants
   SET consumed = TRUE, consumed_at = now(), version = version + 1
 WHERE code = 'code-to-consume';
UPDATE consent_authorization.internal_token_sessions
   SET active = FALSE, revoked_at = now(), version = version + 1
 WHERE jti = 'jti-active';
UPDATE consent_authorization.internal_system_secrets
   SET secret_hash = 'fixture-hash-v2', masked_value = '****wxyz', version_number = 2, updated_at = now()
 WHERE secret_key = 'partner-api';
SQL

backfill 3
check "changed consent UPSERTed" \
  "SELECT status || ':' || version || ':' || (authorized_at IS NOT NULL) FROM consents WHERE consent_id = 'CONS-PENDING'" "AUTHORIZED:1:true"
check "new status gets exactly one new event at the new version" \
  "SELECT topic || ':' || aggregate_version FROM outbox_event WHERE event_id = md5('elms-consent-backfill:CONS-PENDING:AUTHORIZED')::uuid" \
  "evt.of.consent.authorized.v1:1"
check "earlier event kept, total grows by one" "SELECT count(*) FROM outbox_event" "5"
check "code consumed in the monolith is consumed here" \
  "SELECT consumed::text FROM authorization_code_grants WHERE code = 'code-to-consume'" "true"
check "session revoked in the monolith is revoked here" \
  "SELECT active::text || ':' || (revoked_at IS NOT NULL) FROM internal_token_sessions WHERE jti = 'jti-active'" "false:true"
check "newer secret metadata UPSERTed" \
  "SELECT secret_hash || ':' || version_number FROM internal_system_secrets WHERE secret_key = 'partner-api'" "fixture-hash-v2:2"

backfill 4
check "re-run after changes is idempotent" "SELECT count(*) FROM outbox_event" "5"

echo "Backfill rehearsal passed."
