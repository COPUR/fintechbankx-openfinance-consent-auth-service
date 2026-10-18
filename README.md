# fintechbankx-openfinance-consent-auth-service

Bu repository, FinTechBankX DDD/EDA dönüşümünde **svc-of-consent-authorization** servis yetkinliğinin kaynak kodunu, kontratlarını ve operasyonel guardrail'lerini içerir.

## Sorumluluk ve Sahiplik
| Alan | Değer |
|---|---|
| Organizasyon Modeli | Spotify Model (Tribe/Squad) |
| Tribe | Open Finance Tribe |
| Squad | Consent and Authorization Squad |
| Repo Kümesi (Capability) | open_finance |
| Service ID | svc-of-consent-authorization |
| Bounded Context | consent_authorization |
| Wave | 2 |
| Mimari Yaklaşım | DDD + Hexagonal + Event-Driven |

## Sorumluluk Sınırları
- Bu repo kendi bounded context domain modelinin tek yetkili sahibidir.
- Domain kuralları altyapıdan bağımsız tutulur; entegrasyonlar port/adapter katmanında yönetilir.
- API/Event kontratları geriye dönük uyumluluk kontrolleri ile korunur.
- Güvenlik guardrail'leri (mTLS, token doğrulama, idempotency, log hijyeni) CI/CD ile zorlanır.

## Kapsam
### In Scope
- consent_authorization bağlamına ait uygulama kodu, testler ve otomasyon.
- Bu servise ait OpenAPI/AsyncAPI veya şema artefaktları.
- Bu servisin çalışma zamanı operasyonları (gözlemlenebilirlik, release, rollback).

### Out of Scope
- Diğer bounded context'lerin iş kuralları ve veri sahipliği.
- Paylaşımlı DB anti-pattern'i; cross-context doğrudan tablo erişimi.
- Platform dışı gizli bilgi/anahtar yönetimi (merkezi policy dışında local hardcode).

## Mühendislik Standartları
- **TDD öncelikli** geliştirme, birim test + entegrasyon testi.
- **Clean Architecture**: Domain katmanı framework bağımsız.
- **12-Factor** ve environment-driven configuration.
- **FAPI odaklı güvenlik** (OIDC/OAuth2, mTLS, DPoP gereksinimleri ilgili servislerde).
- **PII güvenliği**: loglarda maskeleme, secret'ların source/env içine yazılmaması.

## Branching ve Release Akışı
- Uzun ömürlü branch'ler: `main`, `dev`, `staging`, `local`.
- Feature branch kuralı: `codex/<kisa-aciklama>`.
- Release yaklaşımı: PR + required status checks + tag tabanlı sürümleme.

## Dokümantasyon ve Referanslar
- [Enterprise Architecture Hub](https://github.com/COPUR/fintechbankx-governance-architecture-enablement-enterprise-architecture)
- [Secure Microservices Architecture](https://github.com/COPUR/fintechbankx-governance-architecture-enablement-enterprise-architecture/blob/main/docs/architecture/overview/SECURE_MICROSERVICES_ARCHITECTURE.md)
- [Service Data Ownership Matrix](https://github.com/COPUR/fintechbankx-governance-architecture-enablement-enterprise-architecture/blob/main/docs/enterprisearchitecture/implementation-development/SERVICE_DATA_OWNERSHIP_MATRIX.md)
- [Service API Contracts Index](https://github.com/COPUR/fintechbankx-governance-architecture-enablement-enterprise-architecture/blob/main/docs/enterprisearchitecture/implementation-development/SERVICE_API_CONTRACTS_INDEX.md)
- [Transformation Plan](https://github.com/COPUR/fintechbankx-governance-architecture-enablement-enterprise-architecture/blob/main/docs/enterprisearchitecture/implementation-development/MICROSERVICES_TRANSFORMATION_PLAN.md)
- [Capability Map (PUML)](https://github.com/COPUR/fintechbankx-governance-architecture-enablement-enterprise-architecture/blob/main/docs/puml/service-mesh/enterprise-capability-map.puml)
- [Bu Repo Dokümantasyonu](./docs)

## Güvenlik ve Uyumluluk Notları
- Gerçek secret değerleri repo veya `.env` içinde tutulmaz.
- Secret üretim/rotasyon olayları merkezi log/SIEM'e taşınır.
- CI pipeline, anonimlik ve local-path sızıntısı kontrollerini bloklayıcı olarak çalıştırır.

## Katkı
- Katkı süreci için `CONTRIBUTING.md` ve squad runbook'ları izlenmelidir.
- PR'larda mimari kararlar ADR veya backlog referansı ile ilişkilendirilmelidir.

## Run, test and deploy

| What | Command / path |
|---|---|
| Tests and quality gates | `./gradlew check` (PostgreSQL tests run when `TEST_DB_URL`, `TEST_DB_USERNAME`, `TEST_DB_PASSWORD` are set; without them they skip on a developer machine but fail when `CI=true` or `JENKINS_URL` is set. The Jenkinsfile starts a throwaway `postgres:16-alpine`) |
| Run locally | `SPRING_PROFILES_ACTIVE=local DB_URL=jdbc:postgresql://localhost:5432/<db> SPRING_DATASOURCE_PASSWORD=<password> OIDC_ISSUER_URI=... OIDC_JWK_SET_URI=... ./gradlew bootRun`. The startup TLS assertion is on by default (`fintechbankx.tls.enforce`: every JDBC URL `sslmode=verify-full` with the RDS CA bundle, Kafka `SASL_SSL` or `SSL`); only the `local` profile and the test resources switch it off, and the chart refuses both |
| Database migrations | `src/main/resources/db/migration` (schema `sc_of_consent_authorization`) |
| Contracts | `api/openapi/consent-authorization-service.yaml` (TPP, DPoP), `api/openapi/consent-authorization-service-internal.yaml` (`/api/v1`, Bearer), `api/asyncapi/svc-of-consent-authorization.yaml` |
| Container image | `docker build -t consent-authorization-service .` |
| Kubernetes | `deploy/helm/consent-authorization-service` (namespace `open-finance`) |
| AWS infrastructure | `deploy/terraform` |
| Data split from the monolith | [RUNBOOK-EXTRACT-of-consent_authorization](docs/migration/RUNBOOK-EXTRACT-of-consent_authorization.md) |
| Deployment and Well-Architected mapping | [DEPLOYMENT_AND_WELL_ARCHITECTED](docs/architecture/DEPLOYMENT_AND_WELL_ARCHITECTED.md) |

### Consent model and callers

- **Who may do what.** A TPP (DPoP token on `/open-finance/v1`) creates, reads, lists and revokes only consents whose `participantId` equals its `azp`; it never authorizes (403), and another TPP's consent answers 404. Only the customer authorizes, through a first-party channel on `/api/v1` (token with the `customer_id` claim). Tokens with the service role are refused on `/open-finance/**` (403) and may only call `GET /api/v1/consents/{consentId}`.
- **Accounts.** The TPP's `accountIds` are a request (`requestedAccountIds`). The customer selects a non-empty subset when authorizing; it is required for account-reading scopes. Only that selection is bound and published. An empty `accountIds` means no account access.
- **Lifetime.** A consent may live at most 365 days from creation, within the 366-day retention of the `evt.of.consent.v1` topic.
- **Payment controls.** At creation the TPP may declare `vrpControlParameters` (needs `InitiateVRP`: maximum per payment, periodic limits, currency, validity ending by the consent's expiry) or a `bulkFileDeclaration` (needs `InitiateBulkPayments`: SHA-256 of the file, file type, transaction count, control sum, currency), never both. The customer sees them in the consent views and authorises them as declared; nothing changes them afterwards. They are in every consent view and in the data of every `OpenFinance.Consent.*.v1` event, and absent (not null) when none was declared. Invalid ones are 400 `INVALID_REQUEST`. Mandates and bulk do not enforce them yet.
- **Service callers.** `openfinance.consent.service-callers` allows `svc-pay-bulk-orchestration` and `svc-pay-recurring-mandates` (which binds a mandate to a PSU-authorised INITIATEVRP consent). Payment initiation and request-to-pay do not read consents through `GET /api/v1/consents/{consentId}`.
- **Interim risk: account ownership.** `OPENFINANCE_CONSENT_ACCOUNT_OWNERSHIP_MODE=trusted-channel` (the default) accepts the account selection made in the authenticated first-party channel without asking an account directory, because none exists yet. A compromised or faulty first-party channel could therefore bind an account the customer does not hold. The data services must keep checking ownership on every read until `directory` mode (`OPENFINANCE_CONSENT_ACCOUNT_DIRECTORY_URL`, fails closed with 503) is switched on. Decision record: [DEPLOYMENT_AND_WELL_ARCHITECTED](docs/architecture/DEPLOYMENT_AND_WELL_ARCHITECTED.md#decisions).

### Consent expiry

A scheduled sweep (on by default) expires PENDING and AUTHORIZED consents once `expiresAt` has passed and records the `OpenFinance.Consent.Expired.v1` event (topic `evt.of.consent.v1`) in the same transaction, so consumers learn of the expiry without anyone reading the consent. Every replica runs it; due rows are taken with `FOR UPDATE SKIP LOCKED`, so replicas never expire the same consent twice. Settings under `openfinance.consent.expiry-sweep`: `enabled` (`OPENFINANCE_CONSENT_EXPIRY_SWEEP_ENABLED`, default `true`), `interval` (`OPENFINANCE_CONSENT_EXPIRY_SWEEP_INTERVAL`, default `PT1M`), `page-size` (100) and `max-pages-per-run` (50). A read of an expired consent still expires it on the spot.

### Database roles and migrations

Flyway does not run in the pods. A Helm pre-install/pre-upgrade hook Job (`templates/migration-job.yaml`, `DatabaseMigrationCommand`) applies the migrations as the schema owner, using `<env>/consent-authorization-service/db-migration`. The pods connect as the runtime role, which has DML only and gets its grants from `R__runtime_role_grants.sql`. A new table must be added to that file. The DBA bootstrap is in `db/bootstrap`. Locally, `./gradlew bootRun` still migrates at startup as the datasource user.

### Outbox failures (ADR-021 decision 4)

Payload errors (RecordTooLarge, Serialization, InvalidTopic) park the row and the relay continues. Any other error stops the batch without marking a row, and the relay retries with backoff. Rows are never parked automatically because of time. Metrics: `outbox_oldest_pending_age_seconds` (pages the squad), `outbox_send_failures_total{exception}`, `outbox_relay_halted`, gauge `outbox_parked_rows` (rows parked now) and counter `outbox_parked_events_total{exception}`: one increment per parked row, tagged with the root-cause class or `OperatorPark`. Parked events alert through the platform rule `OutboxEventsParked` (any increase over 15 minutes, warning, routed by squad with namespace fallback); the service ships no parked alert rule. Operators park or replay with `scripts/ops/outbox-park.sh`; an operator park is counted once under the relay lock (column `park_counted`, V6), by the relay and by a scheduled count that runs also while the relay is off, and a replay resets it. The platform alerts `OutboxRelayStalled` (age above 900 s for 5 minutes, critical) and `OutboxSendFailures` (any increase over 10 minutes, warning) cover the relay. The relay is off unless `OUTBOX_RELAY_ENABLED=true`.

Layout: `domain` (consent, PKCE grant, events, ports) <- `application` (use cases) <- `infrastructure` (REST, security, JPA, outbox); the internal JWT lifecycle sits in the same layers as `domain.jwtlifecycle`, `application.jwtlifecycle` and `infrastructure.jwtlifecycle` (the package root is pinned: the only domain package is `com.enterprise.openfinance.consentauthorization.domain`). ArchUnit rules in `HexagonalArchitectureTest` run under `check`.

<!-- cell-architecture-start -->
## Cell-Based Architecture

This repository participates in the FinTechBankX cell-based resilience program.

- Plan: docs/architecture/CELL_BASED_ARCHITECTURE_IMPLEMENTATION_PLAN.md
- Backlog: docs/project-management/CELL_ARCHITECTURE_BACKLOG_BOARD.md
<!-- cell-architecture-end -->
