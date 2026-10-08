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
| Run locally | `DB_URL=jdbc:postgresql://localhost:5432/<db> SPRING_DATASOURCE_PASSWORD=... OIDC_ISSUER_URI=... OIDC_JWK_SET_URI=... ./gradlew bootRun` |
| Database migrations | `src/main/resources/db/migration` (schema `sc_of_consent_authorization`) |
| Contracts | `api/openapi/consent-authorization-service.yaml` (TPP, DPoP), `api/openapi/consent-authorization-service-internal.yaml` (`/api/v1`, Bearer), `api/asyncapi/svc-of-consent-authorization.yaml` |
| Container image | `docker build -t consent-authorization-service .` |
| Kubernetes | `deploy/helm/consent-authorization-service` (namespace `open-finance`) |
| AWS infrastructure | `deploy/terraform` |
| Data split from the monolith | [RUNBOOK-EXTRACT-of-consent_authorization](docs/migration/RUNBOOK-EXTRACT-of-consent_authorization.md) |
| Deployment and Well-Architected mapping | [DEPLOYMENT_AND_WELL_ARCHITECTED](docs/architecture/DEPLOYMENT_AND_WELL_ARCHITECTED.md) |

Layout: `domain` (consent, PKCE grant, events, ports) <- `application` (use cases) <- `infrastructure` (REST, security, JPA, outbox); the internal JWT lifecycle sits in the same layers as `domain.jwtlifecycle`, `application.jwtlifecycle` and `infrastructure.jwtlifecycle` (the package root is pinned: the only domain package is `com.enterprise.openfinance.consentauthorization.domain`). ArchUnit rules in `HexagonalArchitectureTest` run under `check`.

<!-- cell-architecture-start -->
## Cell-Based Architecture

This repository participates in the FinTechBankX cell-based resilience program.

- Plan: docs/architecture/CELL_BASED_ARCHITECTURE_IMPLEMENTATION_PLAN.md
- Backlog: docs/project-management/CELL_ARCHITECTURE_BACKLOG_BOARD.md
<!-- cell-architecture-end -->
