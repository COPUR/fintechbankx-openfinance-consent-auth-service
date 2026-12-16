# RUNBOOK-EXTRACT-of-consent_authorization

This runbook extracts the consent and authorization capability from
`enterprise-loan-management-system` (`services/openfinance-consent-authorization-service`,
schema `consent_authorization`) into `svc-of-consent-authorization` (this
repository). It follows the strangler-fig steps of `fbx-monolith-extraction`.
Status: **Proposed**.

| Field | Value |
|---|---|
| Context / service | `of` / `svc-of-consent-authorization` (slug `consent-authorization-service`) |
| Capability | `consent_authorization` |
| Slice | Consent lifecycle (create, authorize, revoke, expire); PKCE authorization code and token exchange; internal JWT lifecycle; system-secret metadata |
| Owned data | `db_of_consent_authorization_<env>`, schema `sc_of_consent_authorization`, tables `consents`, `consent_scopes`, `consent_accounts`, `consent_requested_accounts`, `consent_vrp_periodic_limits`, `authorization_code_grants`, `internal_token_sessions`, `internal_system_secrets`, `outbox_event`, `dpop_proof_jti` |
| Events | Topic `evt.of.consent.v1`, one topic for the consent aggregate (ADR-019): record key `consentId`; UTF-8 headers `eventType` (`OpenFinance.Consent.{Created,Authorized,Revoked,Expired}.v1`), `eventId` and `correlationId`, plus `traceparent` and `x-fapi-interaction-id` when present (`api/asyncapi/svc-of-consent-authorization.yaml`) |
| Callers | TPPs on `/open-finance/v1` (DPoP): only their own consents, never authorize. First-party channels on `/api/v1` (Bearer with `customer_id`): the customer authorizes and selects accounts. Allow-listed payment services: `GET /api/v1/consents/{consentId}` only |

## 1. Data ownership split

| Monolith object | Owner after the split | Notes |
|---|---|---|
| `consent_authorization.consents` | this service, `consents` | Same columns and version. `revocation_reason` stays private and is never published |
| `consent_authorization.consent_scopes` | this service, `consent_scopes` | Exported normalised (`ReadAccounts` becomes `READACCOUNTS`), as the service stores and publishes them |
| Data services' Mongo `accountIds` (`open_finance_personal_financial_data.ais_consents`, `open_finance_business_financial_data.corporate_consents`, `open_finance_banking_metadata.metadata_consents`) | this service, `consent_requested_accounts` and, once the consent has left `PENDING`, `consent_accounts` | The monolith kept bindings only in Mongo. Sources that disagree bind nothing |
| `authorization_code_grants` | this service | Only unexpired codes move; a consumed code never becomes usable again |
| `internal_token_sessions` | this service | Only unexpired sessions move; revocation is one-way |
| `internal_system_secrets` | this service | Metadata only (masked value, salted hash) |
| `event_outbox` (Debezium) | not migrated | Replaced by `outbox_event` and the polling relay. One current-state event per consent is enqueued instead |

Migrations are in `src/main/resources/db/migration`:

- `V1` creates the schema.
- `V2` creates the outbox.
- `V3` creates the DPoP replay store.
- `V4` separates the requested accounts from the selected accounts.
- `V5` adds outbox failure handling.
- `V6` adds `outbox_event.park_counted` so every park is counted once in `outbox_parked_events_total`.
- `V7` adds the partial index `ix_consents_expiry_due` for the expiry sweep.
- `V8` moves unpublished outbox rows to the aggregate topic `evt.of.consent.v1`.
- `V9` adds `consents.full_balances_granted`.
- `V10` adds the payment controls a participant declares at creation: the `vrp_*` and `bulk_*` columns of `consents` and the table `consent_vrp_periodic_limits`.
- `V11` locks them: triggers refuse, for every role, an UPDATE that changes a `vrp_*` or `bulk_*` column, any UPDATE of a periodic limit, a DELETE of one while its consent exists, and an INSERT except with a VRP consent the same transaction inserted (`consents.created_xact_id`, set and kept by a trigger). It also refuses any change to a consent's `consent_id`, `customer_id` or `participant_id`, and TRUNCATE of `consents` or the limits. The functions resolve names in the service schema with `pg_temp` last. The runtime role has no DELETE on `consents`, only SELECT and INSERT on `consent_vrp_periodic_limits`, and can insert a consent only as PENDING with nothing authorised or revoked (trigger installed by `R__runtime_role_grants.sql`, which knows the role).
- `R__runtime_role_grants.sql` grants the runtime role DML.

The service never reads monolith tables, and the monolith must not read `sc_of_consent_authorization`.

## 2. Database roles (DBA, once per environment)

Terraform creates the cluster, the database and these Secrets Manager containers: `db-app`, `db-migration`, `db-backfill`, `oidc-client` and `internal-auth`, under `<env>/consent-authorization-service/`.

1. Create the owner role, the runtime role and the schema with the RDS-managed admin:
   `psql -v owner_role=consent_authorization_owner -v runtime_role=consent_authorization_app -v db_name=db_of_consent_authorization_<env> -f db/bootstrap/01_roles_and_schema.sql "<admin conninfo>"`.
   Then set both passwords from the secret values. The script is idempotent.
2. Write the owner credential to `db-migration` (`{ "password": "<owner-password>" }`) and the runtime credential to `db-app`.
3. Deploy (`HELM_DRIVER=configmap helm upgrade --install`). The `-migrate` hook Job runs `DatabaseMigrationCommand` as the owner before the pods roll out. The pods connect as `consent_authorization_app` with `SPRING_FLYWAY_ENABLED=false`, and `R__runtime_role_grants.sql` gives that role DML only.
   **Releases installed before the component labels (chart change e9ddd85).** The Deployment selector now includes `app.kubernetes.io/component=service`, and Kubernetes refuses to change a Deployment selector, so `HELM_DRIVER=configmap helm upgrade` fails on such a release ("field is immutable"). For that release only, before the upgrade either delete the Deployment but keep its pods serving (`kubectl -n <namespace> delete deployment consent-authorization-service --cascade=orphan`, then `HELM_DRIVER=configmap helm upgrade --install`; the new ReplicaSet replaces the orphaned pods, which the operator deletes once the new pods are ready), or `helm uninstall` and install again (downtime). No release of this chart is installed yet (2026-10-08), so today this does not apply.
4. After the first deployment, run `db/bootstrap/02_backfill_role_after_migration.sql` to create the backfill role and give it its grants. It refuses to run before V5 exists, because grants on tables that do not exist yet would grant nothing. Put that credential in `db-backfill`. It is never synced to the pods.

Postgres TLS: the Terraform output `jdbc_url` (Helm `config.DB_URL`) uses `sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem`. The chart mounts the platform ConfigMap `rds-ca-bundle` (key `global-bundle.pem`, published by trust-manager) read-only at `/etc/fintechbankx/rds-ca` in the migration Job container and the service container, and refuses to render a `config.DB_URL` without `verify-full` and that `sslrootcert`. Precondition before step 3: `kubectl -n <namespace> get configmap rds-ca-bundle` returns the ConfigMap; without it the migration Job pod stays in ContainerCreating and the hook times out. Aurora also enforces `rds.force_ssl`.

## 3. Backfill and reconciliation

### Where it runs and what it reaches

The backfill runs from an operator host or a CI agent inside the VPC, not in the mesh. That host needs `psql`, `python3` and `pymongo==4.10.1`, and three outbound connections, all over TLS:

| Target | Port | Credential |
|---|---|---|
| Monolith PostgreSQL (`consent_authorization` schema) | 5432 | read-only role |
| Consent service Aurora (`db_of_consent_authorization_<env>`) | 5432 | `consent_backfill` (`db-backfill`) |
| Monolith MongoDB / DocumentDB holding the three collections above | 27017 | read-only user, through `MONGO_URI` |

If the platform runs it as an in-cluster Job instead, that Job needs mesh egress to the monolith Mongo and PostgreSQL hosts: a `ServiceEntry` for each, the Sidecar egress hosts, and NetworkPolicy egress to their CIDRs on 27017 and 5432. It also needs the Aurora access the migration Job has. This is a platform change that is not in this repository.

### Run

```
MONGO_URI='<read-only mongo uri>' \
  db/backfill/run-backfill.sh "<monolith conninfo, read-only role>" "<consent service conninfo, user consent_backfill>"
```

Instead of `MONGO_URI` you can pass `BACKFILL_BINDINGS_CSV` with a file that `export_mongo_bindings.py` wrote. Without either, the run stops: consents would otherwise migrate with no account access.

Corporate balances (`full_balances_granted`, V9): every migrated consent stays `false` (masked). Open-finance decision 4 gives full amounts only on the customer's explicit grant at authorization in this service; the monolith's stored corporate `entitlement` is not such a grant and is not read. A customer who wants full amounts on a migrated consent authorizes a new consent with the grant. `03_reconcile.sql` fails if a migrated consent or its backfilled event says otherwise (`full-balances-on-migrated-consent`, `event-full-balances-differs-from-consent`).

Payment controls (V10: VRP control parameters `vrp_*` with `consent_vrp_periodic_limits`, bulk file declaration `bulk_*`): no migrated consent gets either. The participant declares them when it creates a consent in this service and the customer authorises them as declared; the monolith had neither, so all those columns stay NULL, `consent_vrp_periodic_limits` gets no rows (the backfill role has no grant on it), and the backfilled events carry neither `vrpControlParameters` nor `bulkFileDeclaration` (absent, not null). A migrated VRP or bulk consent therefore carries no declared limits or file in this service; when the mandate and bulk services start enforcing them, they decide how to treat such a consent (failing closed, not as "unlimited", is the safe reading). `03_reconcile.sql` fails if a migrated consent or a backfilled event says otherwise (`payment-controls-on-migrated-consent`, `event-payment-controls-on-migrated-consent`).

1. A preflight check stops the run if V5 is missing or the role lacks its grants.
2. The run exports the monolith tables in one `REPEATABLE READ READ ONLY` snapshot, then exports the Mongo bindings (ids are validated and must be at most 64 characters).
3. It stages everything in `backfill_stage` and merges it (`02_transform_into_consent_service.sql`):
   - A consent is updated only when the monolith version is **higher** and the service row is not `REVOKED` or `EXPIRED`. Equal versions are never overwritten. Terminal states never move back.
   - Bindings are recorded as the request for every consent, and as the grant only once the consent has left `PENDING`. Both inserts happen only when the service row equals the monolith row.
   - Codes and sessions only move towards consumed or revoked. Secrets are upserted on a newer `version_number`.
   - One current-state event is enqueued per consent whose service row equals the monolith row: `eventId = md5('elms-consent-backfill:' || consent_id || ':' || status)::uuid`. A re-run adds nothing, and a later status adds exactly one event.
4. The run reconciles with `db/backfill/reconcile.sh`, which is read-only and idempotent. You can re-run it alone at any time while `backfill_stage` exists. It exits 1 on any `fail` finding.

| Finding | Kind | Action |
|---|---|---|
| `conflict-same-version-different-content` | fail | Both sides changed the consent at the same version. Investigate, decide which side is right, and correct that side with a higher version |
| `conflict-terminal-state-kept` | fail | The service row is `REVOKED` or `EXPIRED` and the monolith differs. The service wins; confirm with the squad and record it |
| `monolith-ahead-not-merged`, `missing-in-service`, `missing-scope`, `missing-current-event` | fail | Re-run the backfill; investigate if it persists |
| `binding-sources-disagree`, `binding-not-migrated`, `event-accounts-differ-from-binding` | fail | Mongo sources disagree, or a binding is missing. The consent has no account access until resolved |
| `code-usable-here-but-consumed-in-monolith`, `session-active-here-but-revoked-in-monolith`, `missing-secret-metadata`, `fingerprint-differs` | fail | Re-run; never hand-edit to make a code usable |
| `service-ahead`, `binding-for-unknown-consent`, `account-scope-without-binding`, `active-beyond-topic-retention` | info | Expected after cutover, or see section 5 |

`scripts/migration/verify-backfill.sh` rehearses all of this against scratch PostgreSQL and a scratch `mongod` in CI (`deploy/data-split-rehearsal`). It covers role bootstrap, grant order, equal-version conflicts, terminal states, idempotent reconcile, disagreeing sources and the operator park and replay path.

## 4. Cutover and rollback

Preconditions:

- The topic `evt.of.consent.v1` exists with 6 partitions, RF 3, `cleanup.policy=delete` and 366-day retention (`retention.ms=31622400000`). It must be raised to 366 days before this version, which accepts 365-day consents, is deployed. If the order is broken, consents older than the old 90-day retention drop out of any projection rebuilt by replay; the data services then refuse those consents with 403. That fails closed, but customers lose access they granted until each consent's next event is published. The per-event topics `evt.of.consent.{created,authorized,revoked,expired}.v1` are no longer used (ADR-019 section 8); nothing was ever published to them.
- The Keycloak client exists.
- The consumer groups `cg.<service>.consent-projection.v1` of `svc-of-personal-financial-data`, `svc-of-business-financial-data` and `svc-of-banking-metadata` are deployed, ready to read from the earliest offset.
- Before step 6: the gateway routes to this service exist and the mesh admits them. Source of truth is the mesh contract in `fintechbankx-platform-mesh-security-service-mesh` PR #11, head `294256a`, `contracts/mesh-contract.yaml`: lines 138-142 (workload `consent-authorization-service`, `apiPrefix: [/open-finance/v1/consents, /oauth2, /api/v1/consents]`) and lines 491-525 (ingress-gateway edges: any method on `/open-finance/v1/consents` and `/open-finance/v1/consents/*`, `GET /oauth2/authorize`, `POST /oauth2/token`, `POST /api/v1/consents/{*}/authorize`, `PATCH /api/v1/consents/{*}/revoke`, `GET /api/v1/consents`). Step 6 does not start until that PR (or its successor with the same edges) is merged and applied. Verify with the route checks below against the staging gateway before the production cutover, and against the production gateway as the first action of step 6.

| Step | Action | Rollback |
|---|---|---|
| 1 | Deploy with `networkPolicy.dataSubnetCidrs` set to the VPC data subnets (Aurora and MSK; the render fails on an empty list or any `/0` entry). The relay stays off (`OUTBOX_RELAY_ENABLED=false`, the default) and there is no gateway route. The migration Job runs | `helm uninstall` and drop `sc_of_consent_authorization`. Nothing else depends on it |
| 2 | Run section 2 step 4, then backfill and reconcile until no `fail` remains. Repeat as often as needed | None needed; the monolith is still authoritative |
| 3 | **Write freeze**: the monolith's consent write paths (create, authorize, revoke, `/oauth2/**`) and its expiry job are paused. Reads continue | Lift the freeze |
| 4 | Run the final backfill. `reconcile.sh` must report no `fail` | Lift the freeze |
| 5 | Enable the relay (`OUTBOX_RELAY_ENABLED=true` with the MSK CIDRs in `networkPolicy.dataSubnetCidrs`). Wait until `outbox.pending.events` is 0 and consumer lag is 0. The data services now project from `evt.of.consent.v1`, reading the `eventType` header and skipping types they do not handle; the events equal the monolith state | Relay off; events stay in `outbox_event`. Consumers ignore versions they already hold |
| 6 | Flip the gateway flag: `/open-finance/v1/consents/**` and `/oauth2/**` go to this service, and first-party channels switch to `/api/v1/consents`. Run the gateway route checks below at once; any `FAIL` means the first rollback case of this row. The monolith stays frozen for consent writes | **Before any write in the service**: flag off, lift the freeze. **After writes in the service**, flipping back would lose them, because there is no reverse sync. Fix forward, or freeze the service's writes and copy its changed consents back by hand (open item) |
| 7 | Retire: after the latest `expires_at` of every consent the monolith created (at most 365 days for new ones), drop the monolith schema. Run `04_drop_stage.sql`, then drop `consent_backfill` and its secret | Restore from snapshot |

Monolith codes expire within minutes (`authorization-code-ttl`), so step 4 normally finds none still usable.

### Gateway route checks

Each probe is unauthenticated and writes nothing. A pass means the gateway routed the request to this service, which answers with its own error: `401` with `WWW-Authenticate: DPoP ...` from the consent API, or `400` with an OAuth error from `/oauth2`. A gateway answer means a missing route or edge: `404` with an empty body (no route) or `403` with `RBAC: access denied` (no mesh edge).

```bash
GW='https://<api-gateway-host>'
probe() {  # probe <method> <path> <expected status> <expected text in headers or body> [curl args]
  local method=$1 path=$2 want=$3 text=$4; shift 4
  local out; out="$(curl -sS -i -X "$method" "$GW$path" "$@")"
  local got; got="$(printf '%s\n' "$out" | head -n 1 | awk '{print $2}')"
  if [ "$got" = "$want" ] && printf '%s' "$out" | grep -qi -- "$text"; then echo "ok   $method $path"
  else echo "FAIL $method $path: got $got"; printf '%s\n' "$out" | head -n 12; fi
}
# TPP consent API (/open-finance/v1/consents/**)
probe POST  /open-finance/v1/consents                    401 'www-authenticate: DPoP' -H 'Content-Type: application/json' -d '{}'
probe GET   /open-finance/v1/consents/route-check        401 'www-authenticate: DPoP'
# PSU authorization flow; the values are deliberately invalid and are rejected before any lookup
probe GET   '/oauth2/authorize?response_type=route-check&client_id=x&redirect_uri=x&scope=x&consent_id=x&code_challenge=x&code_challenge_method=S256' \
            400 '"error":"unsupported_response_type"'
probe POST  /oauth2/token                                400 '"error":"unsupported_grant_type"' \
            -H 'Content-Type: application/x-www-form-urlencoded' \
            --data 'grant_type=route-check&code=x&code_verifier=x&client_id=x&redirect_uri=x'
# First-party channel actions
probe POST  /api/v1/consents/route-check/authorize       401 'www-authenticate: DPoP' -H 'Content-Type: application/json' -d '{}'
probe PATCH /api/v1/consents/route-check/revoke          401 'www-authenticate: DPoP' -H 'Content-Type: application/json' -d '{}'
probe GET   /api/v1/consents                             401 'www-authenticate: DPoP'
```

Paths the gateway must not route here: each of these must get a gateway answer (`403` or `404`) and never the service's `WWW-Authenticate: DPoP` header or JSON body.

```bash
for req in "GET /api/v1/consents/route-check" "POST /oauth2/authorize" "GET /oauth2/token" "GET /internal/v1/business"; do
  set -- $req
  out="$(curl -sS -i -X "$1" "$GW$2")"
  if printf '%s' "$out" | grep -qi 'www-authenticate: DPoP\|"code":\|"error":'; then echo "FAIL $req reached the service"
  else echo "ok   $req stays at the gateway ($(printf '%s\n' "$out" | head -n 1))"; fi
done
```

Any `FAIL` stops step 6: turn the flag off and lift the freeze (no write has reached the service yet), then fix the route or the mesh edge.

## 5. Topic retention and consent lifetime

`evt.of.consent.v1` keeps 366 days with `cleanup.policy=delete`, and the service refuses a consent whose `expiresAt` is more than 365 days after creation (the owner's cap, decided 2026-10-18) (365 periods of 24 hours, not calendar months, so a 12-month consent that spans 29 February is refused). A consumer that replays from the earliest offset therefore sees the latest event of every consent still in force.

Monolith consents may live longer. Reconciliation lists them as `info|active-beyond-topic-retention|<id> expires <date>`. Before step 5, ask the platform to raise `retention.ms` on `evt.of.consent.v1` to cover the latest listed date. Return it to `31622400000` after that date.

### Consent expiry sweep

Each replica runs the expiry sweep every `OPENFINANCE_CONSENT_EXPIRY_SWEEP_INTERVAL` (default `PT1M`, first run one minute after start). It takes due PENDING and AUTHORIZED consents in pages of 100 (`FOR UPDATE SKIP LOCKED`, one transaction per page, at most 50 pages per run), sets them EXPIRED and writes one `OpenFinance.Consent.Expired.v1` row (topic `evt.of.consent.v1`) per consent with the state change. With the relay off (steps 1 to 4) those events wait in the outbox like any other. After the step 4 backfill, consents the monolith left past their expiry are expired by the first sweep; that is expected. Switch it off only for an incident (`OPENFINANCE_CONSENT_EXPIRY_SWEEP_ENABLED=false`): reads still expire a consent on the spot, but consumers then learn of an expiry only when somebody reads the consent. A failing page is logged (`Consent expiry sweep stopped`) and retried on the next run.

## 6. Outbox operations (ADR-021 decision 4)

- Payload errors (RecordTooLarge, Serialization, InvalidTopic) park the row with `parked_reason`, and the relay continues. Later events of the same consent wait behind it.
- Every other error (authorization, broker, timeout, a producer that cannot be built, anything unclassified) stops the batch without marking any row. The relay retries with backoff, from 1 s up to 5 min. **No row is ever parked automatically because of time.**

Alerts. The metrics carry the common tags `app=<service account>` and `service`. The three alerts are platform rules for every relay; this service ships no outbox alert rule of its own.

| Metric | Alert |
|---|---|
| `outbox_oldest_pending_age_seconds` | Platform alert **`OutboxRelayStalled`**: critical page to the owning squad when `max(outbox_oldest_pending_age_seconds) > 900` for 5 minutes |
| `outbox_send_failures_total{exception}` | Platform alert **`OutboxSendFailures`**: warning on any increase over 10 minutes (`increase(outbox_send_failures_total[10m]) > 0`); the tag is the exception class only |
| `outbox_relay_halted` | Shows the relay is backing off; read it together with the age alert |
| `outbox_parked_events_total{exception}` | Counter, one increment per parked row: `exception` is the root-cause class of a payload error, or `OperatorPark` for a park by `outbox-park.sh`. Platform alert **`OutboxEventsParked`**: warning on any increase over 15 minutes, routed by squad with namespace fallback |
| `outbox_parked_rows` | Gauge: rows parked right now (formerly the gauge `outbox_parked_events`) |

Only an operator parks a row for any other reason, by hand, with a reason. Each command records who, when and why:

```
scripts/ops/outbox-park.sh "<consent service conninfo>" list
scripts/ops/outbox-park.sh "<consent service conninfo>" park   <event-id> "<reason>" "<ticket>"
scripts/ops/outbox-park.sh "<consent service conninfo>" replay <event-id> "<reason>" "<ticket>"
```

`park` moves a `PENDING` row to `PARKED`. `replay` moves it back to `PENDING` and keeps the previous reason in `last_error`. The database refuses a `PARKED` row without a reason.

An operator park is counted once (`outbox_parked_events_total{exception="OperatorPark"}`, column `park_counted`) by whichever replica next holds the relay lock: the relay at the start of each run, and a scheduled count (`openfinance.outbox.park-count`, every minute, on by default) that runs also while the relay is off. Before cutover step 5 (relay off) a park is therefore counted within about a minute, not delayed until the relay is enabled; with `park-count.enabled=false` and the relay off it would be counted late, never lost. `replay` resets `park_counted = false`, so a later park is counted again; any hand-written replay SQL must do the same. Rows parked before V6 count as already counted.

Parks during cutover steps 1 to 4 (platform ruling). Operator parks are counted during these steps as well, and the **`OutboxEventsParked`** warning stays active. Do not disable `openfinance.outbox.park-count` and do not drop or relabel `outbox_parked_events_total` to keep the warning quiet. If parity checks or backfill corrections are expected to park rows, the operator creates an Alertmanager silence for the window of steps 1 to 4, with the change ticket in the comment, and expires it as step 5 starts:

```
alertname="OutboxEventsParked"
service="svc-of-consent-authorization"
namespace="open-finance"
```

`service` is the common Micrometer tag (`management.metrics.tags.service`) and `namespace` is the pod namespace that Prometheus attaches (chart value `namespace`). Together they match this service only, so other relays in `open-finance` still alert.

## 7. Verification

- `./gradlew clean check` runs the unit, API and ArchUnit tests and JaCoCo (at least 0.85). With `TEST_DB_URL` it also runs the PostgreSQL tests (Flyway, locking, single-use codes, outbox, runtime role); in CI they fail instead of skipping when `TEST_DB_URL` is missing.
- Run `scripts/migration/verify-backfill.sh` against scratch PostgreSQL and MongoDB.
- After cutover, check that:
  - `outbox_oldest_pending_age_seconds` stays low;
  - there is no `RECONCILIATION FAILED`;
  - the 401, 403 and 404 rates per client in the gateway dashboards stay normal.

## 8. Acceptance checklist

- [x] Service builds and tests standalone, including PostgreSQL integration tests
- [x] Own schema; Flyway as the owner; runtime role with DML only; Hibernate validates at startup
- [x] Events through a transactional outbox to `evt.of.consent.v1`, keyed by `consentId`, `eventType` header
- [x] Backfill with Mongo bindings, safe merges and idempotent reconciliation, rehearsed in CI
- [x] Image, Helm chart and Terraform checked in CI (`Deployability`)
- [ ] Gateway route, flag and monolith write freeze (platform gateway configuration)
- [ ] Topics, Keycloak client and the backfill host's egress set up on the platform
- [ ] Oldest-pending-age alert wired to the squad's pager
- [ ] Production backfill and reconciliation report attached here
