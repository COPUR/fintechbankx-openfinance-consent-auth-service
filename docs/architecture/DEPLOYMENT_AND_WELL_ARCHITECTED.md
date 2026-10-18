# Deployment and AWS Well-Architected mapping

How `svc-of-consent-authorization` runs on AWS, and which file implements each
Well-Architected concern. Status: **Proposed** until the owning squad merges and
deploys it. Claims point at code; anything not listed is not done yet.

## Runtime shape

```
TPPs ── API gateway / Istio ingress ──▶ /open-finance/v1/** (DPoP-bound tokens only)
payment services (svc-pay-*) ─ mesh ──▶ GET /api/v1/consents/{id} (Bearer, role service, allow-list)
first-party channels ──────── mesh ──▶ /api/v1/consents (Bearer, customer_id claim)
                                        │
                     consent-authorization-service pods (EKS, namespace open-finance, 3..12, HPA)
                                        ├─ JDBC ─▶ Aurora PostgreSQL Serverless v2 (Multi-AZ), schema sc_of_consent_authorization
                                        ├─ JWKS ─▶ Keycloak realm fintechbankx
                                        ├─ OTLP ─▶ otel-collector.observability.svc.cluster.local:4318
                                        └─ outbox relay ─▶ Amazon MSK (IAM auth) evt.of.consent.v1 (eventType header names the event)
```

| Artifact | Path |
|---|---|
| Image | `Dockerfile` (layered Spring Boot jar, Temurin 23 JRE, uid 10001, ports 8080/8081) |
| Kubernetes | `deploy/helm/consent-authorization-service` (`values.yaml` prod-shaped, `values-dev.yaml`) |
| AWS | `deploy/terraform` (Aurora, KMS, Secrets Manager containers, IRSA with MSK producer policy, alarms; platform `microservice-base` module) |
| Runtime config | `src/main/resources/application.yml`, `application-kafka-msk.yml`, `application-kafka-strimzi.yml` |
| Contracts | `api/openapi/consent-authorization-service.yaml` (TPP, DPoP), `api/openapi/consent-authorization-service-internal.yaml` (Bearer, /api/v1), `api/asyncapi/svc-of-consent-authorization.yaml` |
| CI proof | `.github/workflows/required-gates.yml` (`./gradlew check` with PostgreSQL), `.github/workflows/deployability.yml` |

## Well-Architected pillars

| Pillar | What is in place | Where |
|---|---|---|
| Operational excellence | Startup/liveness/readiness groups (readiness includes `db`) on management port 8081; Prometheus metrics tagged `service` and `app` (= service account); outbox gauges `outbox_pending_events`, `outbox_oldest_pending_age_seconds`, `outbox_parked_rows` (rows parked now), `outbox_relay_halted` and counters `outbox_send_failures_total{exception}` and `outbox_parked_events_total{exception}` (one increment per parked row, `exception` = root-cause class or `OperatorPark`; operator parks counted under the relay lock by the relay and by a scheduled count that also runs while the relay is off; platform alerts `OutboxRelayStalled` (age above 900 s for 5 minutes, critical), `OutboxSendFailures` (any increase over 10 minutes, warning) and `OutboxEventsParked` (any increase over 15 minutes, warning); the service ships no outbox alert rule); correlation id (`X-FAPI-Interaction-ID`) in MDC, responses and events; W3C `traceparent` stored with each outbox row and sent as a Kafka header; OTLP traces; every AWS resource in Terraform | `application.yml`, `OutboxConfiguration`, `OperatorParkCounter`, `CorrelationIdFilter`, `OutboxConsentEventAdapter`, `deploy/terraform` |
| Security | Keycloak tokens validated for issuer and `aud=svc-of-consent-authorization`; DPoP (RFC 9449) on every `/open-finance/**` request with replay protection in PostgreSQL; caller derived from the token (`azp`, `customer_id`): a TPP sees only its own consents (others answer 404) and never authorizes, only the customer authorizes and selects the accounts, service-role tokens are refused on `/open-finance/**`; payment services limited to a read-only view and an allow-list; Flyway runs as the schema owner in a hook Job and the pods' role has DML only; PKCE S256 with single-use codes under a row lock; non-root, read-only root filesystem, all capabilities dropped; credentials from Secrets Manager via External Secrets; KMS for storage, snapshots and secrets; `rds.force_ssl` and JDBC `sslmode=verify-full` against the platform RDS CA bundle (ConfigMap `rds-ca-bundle` mounted read-only in the migration Job and the pods; the chart refuses any other `config.DB_URL`); a startup TLS assertion that is on by default (`fintechbankx.tls.enforce`, true in `application.yml`; only the `local` profile and the test resources set it false, the chart refuses the key and the profile) checks every JDBC URL, the effective Hikari pool and the Kafka protocol before anything connects; IRSA limited to its SSM parameters and producing to `evt.of.consent.v1` (secrets reach the pod only through External Secrets; the KMS key carries `fintechbankx.io/secrets=true` for ESO); a separate backfill credential, never mounted in pods; NetworkPolicy; events carry ids and facts only (no revocation text) | `ConsentApiSecurityConfiguration`, `DpopProofFilter`, `ConsentCallerResolver`, `AuthorizationCodePkceService`, `deployment.yaml`, `migration-job.yaml`, `configmap.yaml`, `externalsecret.yaml`, `networkpolicy.yaml`, `main.tf`, `outputs.tf`, `ConsentEventEnvelopeFactory` |
| Reliability | Aurora Multi-AZ with reader failover, PITR (`backup_retention_days`, 35 in prod), deletion protection and final snapshot; pods spread across zones, PDB, zero-unavailable rollouts, graceful shutdown; transactional outbox (consent row and event commit together), a scheduled expiry sweep that expires due consents and writes their EXPIRED events without waiting for a read (`FOR UPDATE SKIP LOCKED`, so replicas share it without double processing; `ConsentExpiryConfiguration`), single active relay via advisory lock, ADR-021 decision 4 failure handling (payload errors park, everything else stops the batch and backs off, per-consent order kept), idempotent producer (`acks=all`, bounded `delivery.timeout.ms`); optimistic locking (`@Version`) on consents; re-runnable backfill | `main.tf`, `deployment.yaml`, `pdb.yaml`, `OutboxRelay`, `JpaConsentStore`, `db/backfill` |
| Performance efficiency | Stateless pods scaled by HPA on CPU (a memory target would not scale a JVM down); Aurora Serverless v2 ACUs; virtual threads; indexes for customer and participant lookups and the outbox queue; JDBC batching; lz4 compression and 5 ms linger on the producer | `hpa.yaml`, `main.tf`, `application.yml`, `V1__create_consent_authorization_schema.sql`, `V2__create_outbox.sql` |
| Cost optimization | 0.5 ACU floor and a single instance in dev; 2-4 pods in dev; published outbox rows and DPoP replay entries purged; log retention 30 days outside prod | `environments/dev.tfvars.example`, `values-dev.yaml`, `OutboxRelay`, `ConsentApiSecurityConfiguration.DpopReplayPurge` |
| Sustainability | Scale down to the minimum footprint off-peak (HPA scale-down policy, Serverless ACUs); layered image keeps rebuilds small | `hpa.yaml`, `Dockerfile` |

## Decisions

Status: Proposed. Each entry names who can reverse it.

| Decision | Why | Reversible |
|---|---|---|
| Account ownership is checked in `trusted-channel` mode until an account directory exists | No directory API exists. The first-party channel authenticates the customer and offers only their accounts; the data services still check ownership on every read. Interim risk: a faulty or compromised first-party channel could bind an account the customer does not hold. Switch to `directory` (fails closed) as soon as the directory exists | Yes: one setting, `OPENFINANCE_CONSENT_ACCOUNT_OWNERSHIP_MODE=directory` |
| A consent lives at most 365 days (owner's cap, 2026-10-18), within the 366-day topic retention | A consumer that rebuilds its projection from the earliest offset then sees the latest event of every consent that can still be in force. Migrated monolith consents that expire later are reported by reconciliation, and the topics' retention is raised until they expire (runbook section 5) | Yes, but longer lifetimes need longer retention |
| Flyway runs in a Helm hook Job as the schema owner; the Job pod carries `app.kubernetes.io/name=<service account>` and `app.kubernetes.io/component=db-migration` (cicd-templates 335a345) and runs without a sidecar, under the mesh's policies like any pod in the namespace | The pods keep DML rights only. The mesh grants Aurora egress on the name label; a hook Job has no sidecar lifecycle to manage, and an app init container would have its traffic captured before Envoy starts. Port exclusions are forbidden by the mesh rules. App pods carry `component=service` and every selector (Deployment, Service, PDB, NetworkPolicy, topology spread) includes it, so none selects the Job pod; `networkpolicy-migration.yaml` (a hook) limits the Job pod to DNS and 5432. The Deployment selector changed with this: a release installed before it needs its Deployment deleted (`kubectl delete deployment consent-authorization-service --cascade=orphan`) before the upgrade, because selectors are immutable | Yes |
| Outbox failures follow ADR-021 decision 4 | Only payload errors park automatically. Authorization, broker and unclassified errors stop the batch without marking rows, so a platform outage never parks valid events. The oldest-pending-age alert pages the squad; every park, the relay's or an operator's, increments `outbox_parked_events_total` once (V6 `park_counted`), which the platform alert `OutboxEventsParked` watches | Governance owns ADR-021 |
| The startup TLS assertion is on by default (guardrail 4a, single form, as in loan-lifecycle-core `TlsEnforcement`) | `AwsTransportSecurityConfiguration`, `HikariPoolTlsAssertion` and `DatabaseMigrationCommand` check every context unless `fintechbankx.tls.enforce` (env `FINTECHBANKX_TLS_ENFORCE`) is false, which only `application-local.yml` and the test resources set. No profile or deployment marker is involved, so a pod whose profiles were changed is still checked; the chart refuses the key, every profile name and the JVM options that could carry them | Yes: governance owns guardrail 4a |
| V4 moves pre-existing `consent_accounts` rows to `consent_requested_accounts` | Those rows came from the TPP's request and were never confirmed by the customer. The data is kept, not deleted | Yes: data kept |

## Known gaps

- The container image has not been built here (no Docker daemon); CI `deploy/container-image` is the proof. The migration Job's classpath (`/app/BOOT-INF/classes:/app/BOOT-INF/lib/*`) was checked against an extracted boot jar, not a built image.
- Whether the platform admits a pod with `sidecar.istio.io/inject: "false"` in `open-finance` (the migration Job) is unverified. The Job reaches Aurora on 5432 through the mesh's egress grant on `app.kubernetes.io/name=<service account>` and the chart's `networkpolicy-migration.yaml`.
- The account directory API (`GET /customers/{customerId}/accounts/{accountId}`) is an assumed contract. `terraform fmt -check` and `terraform validate` pass locally (aws provider 5.80 from a mirror).
- Topic `evt.of.consent.v1` (6 partitions, RF 3, 366-day retention) and the Keycloak client `svc-of-consent-authorization` (with the `customer-id` client scope) must exist on the platform before the relay is enabled.
- Secret values for `db-app`, `db-migration`, `db-backfill`, `oidc-client` and `internal-auth` are written out of band; Terraform creates only the containers. `db-migration` is declared in this repository because `microservice-base` at `ref=main` does not create it; switch to a module output once the module provides one.
- DPoP `htu` is checked against `DPOP_PUBLIC_BASE_URL` (the public gateway origin, set per environment in the chart's `config`) plus the request path. Host and `X-Forwarded-*` headers are not trusted (`forward-headers-strategy: none`), so a client cannot choose the URL a proof is valid for. `htu` and the request URI compare after RFC 9449 section 4.3 normalisation (scheme and host case, default port, percent-encoded unreserved characters decoded, other encodings kept with upper-case hex; query and fragment ignored), and the DPoP filter selects requests on the decoded path, so a percent-encoded `/open-finance/` prefix cannot skip it. The service refuses to start if `DPOP_PUBLIC_BASE_URL` is set but empty.
- `LoginAttemptGuard` of the internal JWT endpoints is in memory per replica.
- `/oauth2/authorize` does not itself authenticate the PSU (inherited from the monolith); it relies on the consent having been authorized through `/api/v1`.
- The MSK policy is inline until the platform `msk-client-access` module is released; `microservice-base` is referenced at `ref=main`.
- No load test yet; HPA targets and pool sizes are starting values.
