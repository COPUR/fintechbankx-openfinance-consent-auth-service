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
                                        └─ outbox relay ─▶ Amazon MSK (IAM auth) evt.of.consent.{created,authorized,revoked,expired}.v1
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
| Operational excellence | Startup/liveness/readiness groups (readiness includes `db`) on management port 8081; Prometheus metrics tagged `service`; gauge `outbox.pending.events`; correlation id (`X-FAPI-Interaction-ID`) in MDC, responses and events; W3C `traceparent` stored with each outbox row and sent as a Kafka header; OTLP traces; every AWS resource in Terraform | `application.yml`, `OutboxConfiguration`, `CorrelationIdFilter`, `OutboxConsentEventAdapter`, `deploy/terraform` |
| Security | Keycloak tokens validated for issuer and `aud=svc-of-consent-authorization`; DPoP (RFC 9449) on every `/open-finance/**` request with replay protection in PostgreSQL; caller derived from the token (`azp`, `customer_id`), foreign consents answer 404; payment services limited to a read-only view and an allow-list; PKCE S256 with single-use codes under a row lock; non-root, read-only root filesystem, all capabilities dropped; credentials from Secrets Manager via External Secrets; KMS for storage, snapshots and secrets; `rds.force_ssl`; IRSA limited to its SSM parameters and producing to `evt.of.consent.*` (secrets reach the pod only through External Secrets; the KMS key carries `fintechbankx.io/secrets=true` for ESO); a separate backfill credential, never mounted in pods; NetworkPolicy; events carry ids and facts only (no revocation text) | `ConsentApiSecurityConfiguration`, `DpopProofFilter`, `ConsentCallerResolver`, `AuthorizationCodePkceService`, `deployment.yaml`, `externalsecret.yaml`, `networkpolicy.yaml`, `main.tf`, `ConsentEventEnvelopeFactory` |
| Reliability | Aurora Multi-AZ with reader failover, PITR (`backup_retention_days`, 35 in prod), deletion protection and final snapshot; pods spread across zones, PDB, zero-unavailable rollouts, graceful shutdown; transactional outbox (consent row and event commit together), single active relay via advisory lock, idempotent producer (`acks=all`, bounded `delivery.timeout.ms`); optimistic locking (`@Version`) on consents; re-runnable backfill | `main.tf`, `deployment.yaml`, `pdb.yaml`, `OutboxRelay`, `JpaConsentStore`, `db/backfill` |
| Performance efficiency | Stateless pods scaled by HPA on CPU (a memory target would not scale a JVM down); Aurora Serverless v2 ACUs; virtual threads; indexes for customer and participant lookups and the outbox queue; JDBC batching; lz4 compression and 5 ms linger on the producer | `hpa.yaml`, `main.tf`, `application.yml`, `V1__create_consent_authorization_schema.sql`, `V2__create_outbox.sql` |
| Cost optimization | 0.5 ACU floor and a single instance in dev; 2-4 pods in dev; published outbox rows and DPoP replay entries purged; log retention 30 days outside prod | `environments/dev.tfvars.example`, `values-dev.yaml`, `OutboxRelay`, `ConsentApiSecurityConfiguration.DpopReplayPurge` |
| Sustainability | Scale down to the minimum footprint off-peak (HPA scale-down policy, Serverless ACUs); layered image keeps rebuilds small | `hpa.yaml`, `Dockerfile` |

## Known gaps

- The container image has not been built here (no Docker daemon); CI `deploy/container-image` is the proof. `terraform fmt -check` and `terraform validate` pass locally (aws provider 5.80 from a mirror).
- Topics `evt.of.consent.*.v1` and the Keycloak client `svc-of-consent-authorization` (with the `customer-id` client scope) must exist on the platform before the relay is enabled.
- Secret values for `db-app`, `db-backfill`, `oidc-client` and `internal-auth` are written out of band; Terraform creates only the containers.
- DPoP `htu` is checked against `DPOP_PUBLIC_BASE_URL` (the public gateway origin, set per environment in the chart's `config`) plus the request path. Host and `X-Forwarded-*` headers are not trusted (`forward-headers-strategy: none`), so a client cannot choose the URL a proof is valid for. The service refuses to start if `DPOP_PUBLIC_BASE_URL` is set but empty.
- `LoginAttemptGuard` of the internal JWT endpoints is in memory per replica.
- `/oauth2/authorize` does not itself authenticate the PSU (inherited from the monolith); it relies on the consent having been authorized through `/api/v1`.
- The MSK policy is inline until the platform `msk-client-access` module is released; `microservice-base` is referenced at `ref=main`.
- No load test yet; HPA targets and pool sizes are starting values.
