#!/usr/bin/env bash
# Rehearses the monolith -> svc-of-consent-authorization data split end to end on
# a scratch PostgreSQL and MongoDB, with the production role split:
#   - DBA bootstrap (db/bootstrap/01) creates the owner and runtime roles and the
#     schema; granting the backfill role before the migration is refused (02);
#   - migrations run as the OWNER role (V*, then R__runtime_role_grants.sql with
#     the runtime role), and the runtime role has DML on every table and no DDL;
#   - the backfill runs as its own role, with account bindings exported from
#     MongoDB (db/backfill/export_mongo_bindings.py);
#   - no migrated consent carries the full-balances grant, whatever the
#     monolith's corporate entitlement was (decision 4), and every backfilled
#     event publishes data.fullBalancesGranted false;
#   - no migrated consent declares VRP control parameters or a bulk file (V10),
#     and no backfilled event carries either key;
#   - re-runs change nothing, newer monolith rows are merged, the service's own
#     later writes are kept, equal-version-different-content and terminal-state
#     conflicts fail the run without overwriting, Mongo sources that disagree
#     bind nothing, and the reconciliation can be re-run on its own.
#
# Needs psql and a PostgreSQL role that can create databases and roles (PGHOST,
# PGPORT, PGUSER, PGPASSWORD), python3 with pymongo, and MongoDB: MONGO_URI of a
# scratch server, or MONGOD_BIN to start one here. Used by the deployability
# data-split job.
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
src_db="${BACKFILL_SRC_DB:-elms_consent_backfill_source}"
dst_db="${BACKFILL_DST_DB:-of_consent_backfill_target}"
schema="sc_of_consent_authorization"
owner_role="consent_owner_rehearsal"
runtime_role="consent_app_rehearsal"
backfill_role="consent_backfill_rehearsal"
admin_user="${PGUSER:?PGUSER is required}"
work="$(mktemp -d)"
mongod_pid=""
cleanup() {
  if [ -n "$mongod_pid" ]; then kill "$mongod_pid" 2>/dev/null || true; fi
  rm -rf "$work"
}
trap cleanup EXIT

psql_q() { psql -X -q -v ON_ERROR_STOP=1 "$@"; }
# Logins as the rehearsal roles read their passwords from PGPASSFILE; PGPASSWORD
# (the admin's) would take precedence, so it is removed for those calls.
as_roles() { env -u PGPASSWORD "$@"; }

# Per-run random passwords for the rehearsal roles, kept in a temporary pgpass file.
secret() { python3 -c 'import secrets; print(secrets.token_hex(16))'; }
owner_pw="$(secret)"; runtime_pw="$(secret)"; backfill_pw="$(secret)"
export PGPASSFILE="$work/pgpass"
{
  echo "*:*:*:$owner_role:$owner_pw"
  echo "*:*:*:$runtime_role:$runtime_pw"
  echo "*:*:*:$backfill_role:$backfill_pw"
  echo "*:*:*:$admin_user:${PGPASSWORD-}"
} > "$PGPASSFILE"
chmod 600 "$PGPASSFILE"

# --- MongoDB -----------------------------------------------------------------
if [ -z "${MONGO_URI:-}" ]; then
  if [ -z "${MONGOD_BIN:-}" ]; then
    echo "Set MONGO_URI (scratch MongoDB) or MONGOD_BIN (mongod binary to start)" >&2
    exit 2
  fi
  port="$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')"
  mkdir -p "$work/mongo"
  "$MONGOD_BIN" --dbpath "$work/mongo" --bind_ip 127.0.0.1 --port "$port" --quiet > "$work/mongod.log" 2>&1 &
  mongod_pid=$!
  export MONGO_URI="mongodb://127.0.0.1:$port/"
  for _ in $(seq 1 60); do
    python3 -c 'import os,pymongo; pymongo.MongoClient(os.environ["MONGO_URI"], serverSelectionTimeoutMS=500).admin.command("ping")' 2>/dev/null && break
    sleep 0.5
  done
fi
export MONGO_URI
python3 "$root/db/backfill/test/mongo_fixture.py" initial

# --- PostgreSQL: databases, DBA bootstrap, migration as owner ------------------
for db in "$src_db" "$dst_db"; do
  psql_q -d postgres -c "DROP DATABASE IF EXISTS $db WITH (FORCE)"
done
for role in "$backfill_role" "$runtime_role" "$owner_role"; do
  psql_q -d postgres -c "DROP ROLE IF EXISTS $role"
done
for db in "$src_db" "$dst_db"; do
  psql_q -d postgres -c "CREATE DATABASE $db"
done

psql_q -d "$src_db" -f "$root/db/backfill/test/monolith_fixture.sql"

# VERIFY_KEEP_GOING=1 reports every failing check instead of stopping at the first
# (used to show which checks an older backfill fails).
failures=0
fail() {
  echo "FAIL $*" >&2
  failures=$((failures + 1))
  if [ "${VERIFY_KEEP_GOING:-0}" != "1" ]; then exit 1; fi
}

check() {
  local label="$1" sql="$2" expected="$3" actual
  actual="$(psql -X -At -d "$dst_db" -c "SET search_path = $schema" -c "$sql" | sed '1{/^SET$/d}')"
  if [ "$actual" != "$expected" ]; then
    fail "$label: expected '$expected', got '$actual'"
    return 0
  fi
  echo "ok   $label"
}

echo "--- DBA bootstrap (before the first deployment)"
psql_q -d "$dst_db" -v owner_role="$owner_role" -v runtime_role="$runtime_role" -v db_name="$dst_db" \
  -f "$root/db/bootstrap/01_roles_and_schema.sql"
psql_q -d postgres -c "ALTER ROLE $owner_role PASSWORD '$owner_pw'" -c "ALTER ROLE $runtime_role PASSWORD '$runtime_pw'"

if out="$(psql -X -q -v ON_ERROR_STOP=1 -d "$dst_db" -v backfill_role="$backfill_role" -v db_name="$dst_db" \
      -f "$root/db/bootstrap/02_backfill_role_after_migration.sql" 2>&1)"; then
  fail "backfill grants must be refused before the migration"
fi
echo "$out" | grep -q "is not migrated" || { fail "unexpected error: $out"; }
echo "ok   backfill grants refused before Flyway created the tables"

echo "--- migrations as the owner role (as the Helm migrate Job does)"
while read -r migration; do
  PGOPTIONS="-c search_path=$schema" as_roles psql -X -q -v ON_ERROR_STOP=1 -h "${PGHOST:-localhost}" -U "$owner_role" -d "$dst_db" -f "$migration"
done < <(ls "$root"/src/main/resources/db/migration/V*.sql | sort -V)
sed "s/\${runtime_role}/$runtime_role/g" "$root/src/main/resources/db/migration/R__runtime_role_grants.sql" \
  | PGOPTIONS="-c search_path=$schema" as_roles psql -X -q -v ON_ERROR_STOP=1 -h "${PGHOST:-localhost}" -U "$owner_role" -d "$dst_db"

check "every table is owned by the migration role" \
  "SELECT count(*) FROM pg_tables WHERE schemaname = '$schema' AND tableowner <> '$owner_role'" "0"
check "runtime role has DML on every service table" \
  "SELECT count(*) FROM pg_tables WHERE schemaname = '$schema'
     AND NOT has_table_privilege('$runtime_role', schemaname || '.' || tablename, 'SELECT, INSERT, UPDATE, DELETE')" "0"
check "runtime role cannot delete consents" \
  "SELECT has_table_privilege('$runtime_role', '$schema.consents', 'DELETE')::text" "false"
check "runtime role cannot change or remove declared periodic limits" \
  "SELECT (has_table_privilege('$runtime_role', '$schema.consent_vrp_periodic_limits', 'UPDATE')
        OR has_table_privilege('$runtime_role', '$schema.consent_vrp_periodic_limits', 'DELETE'))::text" "false"
check "runtime role cannot create objects in the schema" \
  "SELECT has_schema_privilege('$runtime_role', '$schema', 'CREATE')::text" "false"
if as_roles psql -X -q -h "${PGHOST:-localhost}" -U "$runtime_role" -d "$dst_db" -c "CREATE TABLE $schema.not_allowed (id int)" 2>/dev/null; then
  fail "runtime role could create a table"
fi
echo "ok   runtime role DDL refused"
if as_roles psql -X -q -v ON_ERROR_STOP=1 -h "${PGHOST:-localhost}" -U "$runtime_role" -d "$dst_db" -c \
     "INSERT INTO $schema.consents (consent_id, customer_id, participant_id, purpose, status, created_at, expires_at, authorized_at)
      VALUES ('CONS-PLANTED', 'CUST-X', 'TPP-X', 'x', 'AUTHORIZED', now(), now() + interval '1 day', now())" 2>/dev/null; then
  fail "runtime role could insert an authorised consent"
fi
echo "ok   runtime role cannot insert a consent past PENDING"
as_roles psql -X -q -v ON_ERROR_STOP=1 -h "${PGHOST:-localhost}" -U "$runtime_role" -d "$dst_db" \
  -c "INSERT INTO $schema.dpop_proof_jti VALUES ('rehearsal', now())" -c "DELETE FROM $schema.dpop_proof_jti"
echo "ok   runtime role DML works"

echo "--- backfill role, granted after the migration"
psql_q -d "$dst_db" -v backfill_role="$backfill_role" -v db_name="$dst_db" \
  -f "$root/db/bootstrap/02_backfill_role_after_migration.sql"
psql_q -d postgres -c "ALTER ROLE $backfill_role PASSWORD '$backfill_pw'"
psql_q -d "$dst_db" -v backfill_role="$backfill_role" -v db_name="$dst_db" \
  -f "$root/db/bootstrap/02_backfill_role_after_migration.sql"
echo "ok   backfill grants are idempotent"

target="host=${PGHOST:-localhost} dbname=$dst_db user=$backfill_role"
source_conn="host=${PGHOST:-localhost} dbname=$src_db user=$admin_user"

backfill() {
  echo "--- backfill run $1"
  as_roles "$root/db/backfill/run-backfill.sh" "$source_conn" "$target" 2>&1 | tee "$work/run-$1.log"
  return "${PIPESTATUS[0]}"
}

expect_failure() {
  local run="$1" finding="$2"
  if backfill "$run"; then
    fail "backfill run $run should have failed on $finding"
  fi
  grep -q "fail|$finding" "$work/run-$run.log" || { fail "run $run did not report $finding"; }
  echo "ok   run $run failed and reported $finding"
}

initial_state_checks() {
  check "all consents copied with status and version" \
    "SELECT string_agg(consent_id || ':' || status || ':' || version, ',' ORDER BY consent_id) FROM consents" \
    "CONS-AUTHORIZED:AUTHORIZED:1,CONS-CORP-BLANK:AUTHORIZED:1,CONS-CORP-FULL:AUTHORIZED:1,CONS-CORP-RESTRICTED:AUTHORIZED:1,CONS-EXPIRED:EXPIRED:2,CONS-PENDING:PENDING:0,CONS-REVOKED:REVOKED:2"
  check "scopes copied" "SELECT count(*) FROM consent_scopes" "12"
  check "account bindings come from the data services' MongoDB" \
    "SELECT string_agg(consent_id || '>' || account_id, ',' ORDER BY consent_id, account_id) FROM consent_accounts" \
    "CONS-AUTHORIZED>ACC-100-1,CONS-AUTHORIZED>ACC-100-2,CONS-CORP-BLANK>ACC-400-1,CONS-CORP-FULL>ACC-400-2,CONS-CORP-RESTRICTED>ACC-400-3,CONS-REVOKED>ACC-200-1"
  check "a PENDING consent's binding is recorded as the request only, never as a grant" \
    "SELECT string_agg(consent_id || '>' || account_id, ',' ORDER BY consent_id, account_id) FROM consent_requested_accounts" \
    "CONS-AUTHORIZED>ACC-100-1,CONS-AUTHORIZED>ACC-100-2,CONS-CORP-BLANK>ACC-400-1,CONS-CORP-FULL>ACC-400-2,CONS-CORP-RESTRICTED>ACC-400-3,CONS-PENDING>ACC-100-1,CONS-REVOKED>ACC-200-1"
  check "the Created event of a PENDING consent publishes no accounts" \
    "SELECT (payload->'data'->'accountIds')::text FROM outbox_event WHERE event_id = md5('elms-consent-backfill:CONS-PENDING:PENDING')::uuid" \
    "[]"
  check "a binding for a consent the monolith does not know is not copied" \
    "SELECT count(*) FROM consent_accounts WHERE consent_id = 'CONS-ORPHAN'" "0"
  check "only unconsumed, unexpired codes copied" \
    "SELECT string_agg(code, ',' ORDER BY code) FROM authorization_code_grants" "code-to-consume,code-usable"
  check "only active, unexpired sessions copied" \
    "SELECT string_agg(jti, ',' ORDER BY jti) FROM internal_token_sessions" "jti-active"
  check "secret metadata copied" \
    "SELECT secret_key || ':' || version_number FROM internal_system_secrets" "partner-api:1"
  check "one current-state event per consent on the aggregate topic, event type by status" \
    "SELECT string_agg(aggregate_id || '>' || topic || ':' || event_type, ',' ORDER BY aggregate_id) FROM outbox_event" \
    "CONS-AUTHORIZED>evt.of.consent.v1:OpenFinance.Consent.Authorized.v1,CONS-CORP-BLANK>evt.of.consent.v1:OpenFinance.Consent.Authorized.v1,CONS-CORP-FULL>evt.of.consent.v1:OpenFinance.Consent.Authorized.v1,CONS-CORP-RESTRICTED>evt.of.consent.v1:OpenFinance.Consent.Authorized.v1,CONS-EXPIRED>evt.of.consent.v1:OpenFinance.Consent.Expired.v1,CONS-PENDING>evt.of.consent.v1:OpenFinance.Consent.Created.v1,CONS-REVOKED>evt.of.consent.v1:OpenFinance.Consent.Revoked.v1"
  check "no migrated consent carries the full-balances grant, not even with a FULL entitlement" \
    "SELECT string_agg(consent_id || ':' || full_balances_granted, ',' ORDER BY consent_id) FROM consents" \
    "CONS-AUTHORIZED:false,CONS-CORP-BLANK:false,CONS-CORP-FULL:false,CONS-CORP-RESTRICTED:false,CONS-EXPIRED:false,CONS-PENDING:false,CONS-REVOKED:false"
  check "every backfilled event publishes fullBalancesGranted false" \
    "SELECT string_agg(aggregate_id || ':' || jsonb_typeof(payload->'data'->'fullBalancesGranted') || ':' || (payload->'data'->>'fullBalancesGranted'), ',' ORDER BY aggregate_id) FROM outbox_event" \
    "CONS-AUTHORIZED:boolean:false,CONS-CORP-BLANK:boolean:false,CONS-CORP-FULL:boolean:false,CONS-CORP-RESTRICTED:boolean:false,CONS-EXPIRED:boolean:false,CONS-PENDING:boolean:false,CONS-REVOKED:boolean:false"
  check "no migrated consent declares VRP control parameters or a bulk file" \
    "SELECT count(*) FROM consents WHERE vrp_maximum_individual_amount IS NOT NULL OR bulk_file_hash IS NOT NULL" "0"
  check "no migrated consent has VRP periodic limits" "SELECT count(*) FROM consent_vrp_periodic_limits" "0"
  check "no backfilled event carries vrpControlParameters or bulkFileDeclaration" \
    "SELECT count(*) FROM outbox_event WHERE payload->'data' ? 'vrpControlParameters' OR payload->'data' ? 'bulkFileDeclaration'" "0"
}

backfill 1 || fail "backfill run 1 exited non-zero"
initial_state_checks
check "deterministic event id" \
  "SELECT count(*) FROM outbox_event WHERE event_id = md5('elms-consent-backfill:CONS-REVOKED:REVOKED')::uuid AND aggregate_version = 2" "1"
check "envelope matches the AsyncAPI contract: scopes normalised as the service emits them, accountIds are the migrated binding" \
  "SELECT concat_ws('|', payload->>'eventType', payload->>'producer', payload->>'occurredAt', payload->'aggregateVersion', payload->'data'->'scopes', payload->'data'->'accountIds') FROM outbox_event WHERE aggregate_id = 'CONS-AUTHORIZED'" \
  'OpenFinance.Consent.Authorized.v1|svc-of-consent-authorization|2026-09-02T09:05:30.250Z|1|["READACCOUNTS", "READTRANSACTIONS"]|["ACC-100-1", "ACC-100-2"]'
check "envelope keys" \
  "SELECT string_agg(k, ',' ORDER BY k) FROM outbox_event, jsonb_object_keys(payload) k WHERE aggregate_id = 'CONS-PENDING'" \
  "aggregateId,aggregateVersion,causationId,correlationId,data,eventId,eventType,occurredAt,producer"
check "revocation text never published" \
  "SELECT count(*) FROM outbox_event WHERE payload::text LIKE '%Customer request%'" "0"
check "backfill events are pending for the relay" \
  "SELECT count(*) FROM outbox_event WHERE correlation_id NOT LIKE 'backfill:%' OR published_at IS NOT NULL OR status <> 'PENDING'" "0"
grep -q "info|binding-for-unknown-consent|CONS-ORPHAN" "$work/run-1.log" || { fail "orphan binding reported"; }
echo "ok   orphan binding reported"
grep -q "info|active-beyond-topic-retention|CONS-AUTHORIZED" "$work/run-1.log" || { fail "consents beyond the 366-day topic retention reported"; }
echo "ok   consents beyond the 366-day topic retention reported"

backfill 2 || fail "backfill run 2 exited non-zero"
initial_state_checks
check "second run enqueues nothing new" "SELECT count(*) FROM outbox_event" "7"

echo "--- reconciliation on its own, twice (idempotent, stage kept)"
as_roles "$root/db/backfill/reconcile.sh" "$target" > "$work/reconcile-a.log" 2>&1 || fail "standalone reconcile failed: $(tail -2 "$work/reconcile-a.log")"
as_roles "$root/db/backfill/reconcile.sh" "$target" > "$work/reconcile-b.log" 2>&1 || fail "standalone reconcile re-run failed: $(tail -2 "$work/reconcile-b.log")"
if diff "$work/reconcile-a.log" "$work/reconcile-b.log"; then echo "ok   reconcile re-runs give the same report"; else fail "reconcile re-runs differ or fail"; fi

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

backfill 3 || fail "backfill run 3 exited non-zero"
check "changed consent merged" \
  "SELECT status || ':' || version || ':' || (authorized_at IS NOT NULL) FROM consents WHERE consent_id = 'CONS-PENDING'" "AUTHORIZED:1:true"
check "new status gets exactly one new event at the new version, with the binding" \
  "SELECT topic || ':' || event_type || ':' || aggregate_version || ':' || (payload->'data'->'accountIds')::text FROM outbox_event WHERE event_id = md5('elms-consent-backfill:CONS-PENDING:AUTHORIZED')::uuid" \
  'evt.of.consent.v1:OpenFinance.Consent.Authorized.v1:1:["ACC-100-1"]'
check "earlier event kept, total grows by one" "SELECT count(*) FROM outbox_event" "8"
check "a consent authorized later in the monolith still migrates without the grant, and its event says so" \
  "SELECT c.full_balances_granted || ':' || (o.payload->'data'->>'fullBalancesGranted') FROM consents c JOIN outbox_event o ON o.event_id = md5('elms-consent-backfill:CONS-PENDING:AUTHORIZED')::uuid WHERE c.consent_id = 'CONS-PENDING'" \
  "false:false"
check "code consumed in the monolith is consumed here" \
  "SELECT consumed::text FROM authorization_code_grants WHERE code = 'code-to-consume'" "true"
check "session revoked in the monolith is revoked here" \
  "SELECT active::text || ':' || (revoked_at IS NOT NULL) FROM internal_token_sessions WHERE jti = 'jti-active'" "false:true"
check "newer secret metadata merged" \
  "SELECT secret_hash || ':' || version_number FROM internal_system_secrets WHERE secret_key = 'partner-api'" "fixture-hash-v2:2"

backfill 4 || fail "backfill run 4 exited non-zero"
check "re-run after changes is idempotent" "SELECT count(*) FROM outbox_event" "8"

echo "--- the service revokes a consent after the flag flip (service ahead of the monolith)"
as_roles psql -X -q -v ON_ERROR_STOP=1 -h "${PGHOST:-localhost}" -U "$runtime_role" -d "$dst_db" -c "UPDATE $schema.consents
   SET status = 'REVOKED', revoked_at = TIMESTAMPTZ '2026-10-05 08:00:00+00', revocation_reason = 'PSU revoked in the service', version = 2
 WHERE consent_id = 'CONS-AUTHORIZED'"
backfill 5 || fail "backfill run 5 exited non-zero"
grep -q "info|service-ahead|CONS-AUTHORIZED" "$work/run-5.log" || { fail "service-ahead reported as info, run passes"; }
echo "ok   service-ahead reported as info, run passes"
check "the service's revocation is kept" \
  "SELECT status || ':' || version FROM consents WHERE consent_id = 'CONS-AUTHORIZED'" "REVOKED:2"

echo "--- equal version, different content in the monolith: conflict, never overwritten"
psql_q -d "$src_db" -c "UPDATE consent_authorization.consents SET version = 2, purpose = 'Changed in the monolith'
 WHERE consent_id = 'CONS-AUTHORIZED'"
expect_failure 6 "conflict-same-version-different-content|CONS-AUTHORIZED"
check "conflicting row not overwritten" \
  "SELECT status || ':' || version || ':' || purpose FROM consents WHERE consent_id = 'CONS-AUTHORIZED'" \
  "REVOKED:2:Account information"

echo "--- higher monolith version on a consent the service ended: terminal state kept"
psql_q -d "$src_db" -c "UPDATE consent_authorization.consents SET version = 3 WHERE consent_id = 'CONS-AUTHORIZED'"
expect_failure 7 "conflict-terminal-state-kept|CONS-AUTHORIZED"
check "revoked consent never goes back to AUTHORIZED" \
  "SELECT status || ':' || version FROM consents WHERE consent_id = 'CONS-AUTHORIZED'" "REVOKED:2"
check "conflicts enqueue no events" "SELECT count(*) FROM outbox_event" "8"

echo "--- reconciliation on its own after conflicts: same findings every time"
for attempt in a b; do
  if as_roles "$root/db/backfill/reconcile.sh" "$target" > "$work/reconcile-conflict-$attempt.log" 2>&1; then
    fail "reconcile must report the open conflict"
  fi
done
if diff "$work/reconcile-conflict-a.log" "$work/reconcile-conflict-b.log"; then echo "ok   reconcile is idempotent with open conflicts"; else fail "reconcile with open conflicts is not idempotent"; fi

echo "--- Mongo sources that disagree bind nothing"
psql_q -d "$src_db" <<'SQL'
INSERT INTO consent_authorization.consents
    (consent_id, customer_id, participant_id, purpose, status, created_at, expires_at, authorized_at, version)
VALUES ('CONS-DISAGREE', 'CUST-300', 'TPP-003', 'Account information', 'AUTHORIZED',
        TIMESTAMPTZ '2026-09-10 10:00:00+00', TIMESTAMPTZ '2026-12-01 10:00:00+00', TIMESTAMPTZ '2026-09-10 10:01:00+00', 1);
INSERT INTO consent_authorization.consent_scopes VALUES ('CONS-DISAGREE', 'ReadAccounts');
SQL
python3 "$root/db/backfill/test/mongo_fixture.py" disagree
expect_failure 8 "binding-sources-disagree|CONS-DISAGREE"
check "no binding when the sources disagree" "SELECT count(*) FROM consent_accounts WHERE consent_id = 'CONS-DISAGREE'" "0"
check "the consent itself is migrated (no account access)" \
  "SELECT status FROM consents WHERE consent_id = 'CONS-DISAGREE'" "AUTHORIZED"

echo "--- operator park and replay (ADR-021 decision 4), as the runtime role"
ops="$root/scripts/ops/outbox-park.sh"
runtime_conn="host=${PGHOST:-localhost} dbname=$dst_db user=$runtime_role"
event="$(psql_q -At -d "$dst_db" -c "SELECT md5('elms-consent-backfill:CONS-AUTHORIZED:AUTHORIZED')::uuid")"
if as_roles "$ops" "$runtime_conn" park "$event" " " >/dev/null 2>&1; then fail "park without a reason must be refused"; else echo "ok   park without a reason refused"; fi
as_roles "$ops" "$runtime_conn" park "$event" "consumer cannot read it" "INC-1" >/dev/null || fail "operator park failed"
check "operator park records who, when and why" \
  "SELECT status || '|' || (parked_reason LIKE 'park by $runtime_role at %: consumer cannot read it INC-1') FROM outbox_event WHERE event_id = '$event'" \
  "PARKED|true"
check "operator park is left for the relay to count once" \
  "SELECT park_counted FROM outbox_event WHERE event_id = '$event'" "f"
psql_q -d "$dst_db" -c "UPDATE sc_of_consent_authorization.outbox_event SET park_counted = true WHERE event_id = '$event'"
as_roles "$ops" "$runtime_conn" list | grep -q "^$event|PARKED|" || fail "list shows the parked row"
if as_roles "$ops" "$runtime_conn" park "$event" "again" >/dev/null 2>&1; then fail "parking a parked row must fail"; else echo "ok   parking a parked row refused"; fi
as_roles "$ops" "$runtime_conn" replay "$event" "consumer fixed" "INC-1" >/dev/null || fail "operator replay failed"
check "replay makes the row pending again and keeps the history" \
  "SELECT status || '|' || (parked_reason IS NULL) || '|' || (last_error LIKE 'replay by %: consumer fixed INC-1; was parked: park by %') FROM outbox_event WHERE event_id = '$event'" \
  "PENDING|true|true"
check "replay resets park_counted so a later park is counted again" \
  "SELECT park_counted FROM outbox_event WHERE event_id = '$event'" "f"

if [ "$failures" -ne 0 ]; then
  echo "Backfill rehearsal FAILED: $failures check(s)" >&2
  exit 1
fi
echo "Backfill rehearsal passed."
