# Contributing

Please follow repository standards for architecture, testing, and security.

## Publication-Safe Contribution Rules

- Do not commit local machine paths (for example: a user home directory such as `<home>/<user>/...` on any operating system).
- Do not commit personal identifiers in logs, examples, or screenshots.
- Do not commit secrets, credentials, private keys, or tokens.
- Keep README/document links valid and repository-local (or explicit public URLs).

## Database changes

- Migrations run as the schema owner in the Helm migration Job; the runtime role has DML only. Add every new table to `src/main/resources/db/migration/R__runtime_role_grants.sql`, or the pods cannot read it.
- Do not edit a released `V*` migration; add a new one.
