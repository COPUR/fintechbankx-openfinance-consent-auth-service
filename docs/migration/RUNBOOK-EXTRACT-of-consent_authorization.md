# RUNBOOK-EXTRACT-of-consent_authorization

Extraction of the consent and authorization capability from
`enterprise-loan-management-system` (`services/openfinance-consent-authorization-service`,
schema `consent_authorization`) into `svc-of-consent-authorization` (this
repository), following the strangler-fig steps of `fbx-monolith-extraction`.
Status: **Proposed**.

| Field | Value |
|---|---|
| Context / service | `of` / `svc-of-consent-authorization` (slug `consent-authorization-service`) |
| Capability | `consent_authorization` |
| Slice | Consent lifecycle (create, authorize, revoke, expire), PKCE authorization code and token exchange, internal JWT lifecycle and system-secret metadata |
| Owned data | `db_of_consent_authorization_<env>`, schema `sc_of_consent_authorization`: `consents`, `consent_scopes`, `consent_accounts`, `authorization_code_grants`, `internal_token_sessions`, `internal_system_secrets`, `outbox_event`, `dpop_proof_jti` |
| Events | `evt.of.consent.{created,authorized,revoked,expired}.v1` (`api/asyncapi/svc-of-consent-authorization.yaml`) |
| Callers | TPPs on `/open-finance/v1` (DPoP); first-party channels and allow-listed payment services on `/api/v1` (Bearer) |

## 1. Data ownership split

| Monolith object (`consent_authorization`) | Owner after the split | Notes |
|---|---|---|
| `consents` | this service, `consents` | same columns and version; `revocation_reason` stays private, never published |
| `consent_scopes` | this service, `consent_scopes` | fixed at creation |
| — | this service, `consent_accounts` | new optional account binding; monolith consents have none |
| `authorization_code_grants` | this service | only unexpired codes move; a consumed code never becomes usable again |
| `internal_token_sessions` | this service | only unexpired sessions move; revocation is one-way |
| `internal_system_secrets` | this service | metadata only (masked value, salted hash) |
| `event_outbox` (Debezium) | not migrated | replaced by `outbox_event` and the polling relay; one current-state event per consent is enqueued instead |

Flyway migrations: `src/main/resources/db/migration/V1__create_consent_authorization_schema.sql`, `V2__create_outbox.sql`, `V3__create_dpop_replay_store.sql`. The service never reads monolith tables and the monolith must not read `sc_of_consent_authorization`.

## 2. Database bootstrap (DBA, once per environment)

Terraform creates the cluster and database with the RDS-managed admin `consent_admin`. With that credential:

```sql
CREATE ROLE consent_authorization_app LOGIN PASSWORD '<generated>';
CREATE SCHEMA IF NOT EXISTS sc_of_consent_authorization AUTHORIZATION consent_authorization_app;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
```

Write `{"username":"consent_authorization_app","password":"<generated>"}` to `<env>/consent-authorization-service/db-app`. Flyway runs as this role at startup.

The backfill never uses the runtime credential. Create a separate role for it and
drop it after the cutover:

```sql
CREATE ROLE consent_backfill LOGIN PASSWORD '<generated>';
GRANT CREATE ON DATABASE db_of_consent_authorization_<env> TO consent_backfill;   -- backfill_stage schema
GRANT USAGE ON SCHEMA sc_of_consent_authorization TO consent_backfill;
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA sc_of_consent_authorization TO consent_backfill;
```

Its credential lives in `<env>/consent-authorization-service/db-backfill` (not synced to the pods). On the monolith side the export uses a read-only role.

## 3. Backfill and reconciliation

`db/backfill/run-backfill.sh "<monolith conninfo, read-only role>" "<consent service conninfo, user consent_backfill>"`

1. Exports the five tables in one `REPEATABLE READ READ ONLY` snapshot (codes and sessions only if unexpired).
2. Stages them in `backfill_stage` and merges them (`02_transform_into_consent_service.sql`): consents UPSERT when the service row is older (lower version) or differs at the same version, never when the service is ahead; scopes insert-only; codes and sessions only move towards consumed or revoked; secrets UPSERT on newer `version_number`.
3. Enqueues one current-state event per consent whose service row equals the monolith row: topic by status (`PENDING` -> created, else the status), `eventId = md5('elms-consent-backfill:' || consent_id || ':' || status)::uuid`, `aggregateVersion` = consent version, correlation id `backfill:elms-consent:<consentId>` (the relay sends no `x-fapi-interaction-id` for these). A re-run adds nothing; a status change since the last run adds exactly one event.
4. Reconciles (`03_reconcile.sql`): count, authorized count and an id/status/version fingerprint must match the monolith; missing scopes, missing events, codes usable here but consumed in the monolith, sessions active here but revoked there, or missing secret metadata fail the run.

`scripts/migration/verify-backfill.sh` rehearses four runs on scratch PostgreSQL (including monolith changes between runs) and runs in CI as `deploy/data-split-rehearsal`.

## 4. Cutover plan

| Step | Action | Rollback |
|---|---|---|
| 1 | Deploy with `OUTBOX_RELAY_ENABLED=false`; run the backfill; reconcile | drop `sc_of_consent_authorization`; nothing else changed |
| 2 | Gateway: route `/open-finance/v1/consents/**` and `/oauth2/**` to this service behind a flag; first-party channels switch to `/api/v1/consents` | flag off (monolith still authoritative) |
| 3 | Re-run the backfill for rows the monolith wrote before the flag flipped; reconcile | flag off |
| 4 | Enable the relay; consumers (data services, payment services) move from the Debezium stream to `evt.of.consent.*.v1` | relay off; events stay in `outbox_event` |
| 5 | Monolith stops writing `consent_authorization.*` | flag off; monolith tables intact |
| 6 | After the longest consent expiry window, drop the monolith schema | restore from snapshot |

Codes issued by the monolith expire within minutes (`authorization-code-ttl`), so step 3 normally finds none still usable.

## 5. Verification

- `./gradlew check` (unit, API, ArchUnit, JaCoCo >= 0.85) and with `TEST_DB_URL` the PostgreSQL tests (Flyway, locking, outbox).
- `scripts/migration/verify-backfill.sh` against a scratch PostgreSQL.
- After cutover: `outbox.pending.events` near zero, no `RECONCILIATION FAILED`, 401/403 rates per client in the gateway dashboards.

## 6. Acceptance checklist

- [x] Service builds and tests standalone, including PostgreSQL integration tests
- [x] Own schema and Flyway migrations; Hibernate validates at startup
- [x] Events through a transactional outbox to `evt.of.consent.*.v1`
- [x] Backfill with UPSERT re-runs rehearsed in CI
- [x] Image, Helm chart and Terraform checked in CI (`Deployability`)
- [ ] Gateway route and flag (platform gateway configuration)
- [ ] Topics and Keycloak client created on the platform
- [ ] Production backfill and reconciliation report attached here
