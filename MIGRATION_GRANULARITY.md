# Migration Granularity Notes

- Repository: `fintechbankx-openfinance-consent-authorization-service`
- Source monorepo: `enterprise-loan-management-system`
- Sync date: `2026-03-15`
- Sync branch: `chore/granular-source-sync-20260313`

## Applied Rules

- dir: `services/openfinance-consent-authorization-service` -> `.`
- file: `api/openapi/consent-authorization-service.yaml` -> `api/openapi/consent-authorization-service.yaml`
- dir: `infra/terraform/services/consent-and-authorization-service` -> `infra/terraform/consent-and-authorization-service` (replaced by `deploy/terraform`)
- file: `docs/architecture/open-finance/capabilities/hld/consent-management-system-hld.md` -> `docs/hld/consent-management-system-hld.md`
- file: `docs/architecture/open-finance/capabilities/test-suites/caap-authentication-redirection-test-suite.md` -> `docs/test-suites/caap-authentication-redirection-test-suite.md`
- file: `docs/architecture/open-finance/capabilities/test-suites/trust-framework-onboarding-test-suite.md` -> `docs/test-suites/trust-framework-onboarding-test-suite.md`

## Notes

- 2026-10-08: seed turned into a deployable service. It owns `sc_of_consent_authorization` with its own Flyway migrations and publishes to `evt.of.consent.v1` (one topic per aggregate, ADR-019; per-event topics until 2026-10-10) through a transactional outbox; the monolith's `consent_authorization` rows move with `db/backfill/run-backfill.sh` (see `docs/migration/RUNBOOK-EXTRACT-of-consent_authorization.md`). `infrastructure/` and `infra/terraform/` were replaced by `Dockerfile`, `deploy/helm` and `deploy/terraform`.

- This is an extraction seed for bounded-context split migration.
- Follow-up refactoring may be needed to remove residual cross-context coupling.
- Build artifacts and local machine files are excluded by policy.

