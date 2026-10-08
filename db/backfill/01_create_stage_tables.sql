-- Step 1 of the consent data split: staging tables in the CONSENT SERVICE
-- database (db_of_consent_authorization_<env>) that receive a CSV copy of the
-- monolith's consent_authorization schema (enterprise-loan-management-system,
-- services/openfinance-consent-authorization-service V1). Columns mirror the
-- monolith; the Debezium event_outbox is not copied (one current-state event
-- per consent is enqueued instead, see 02).

\set ON_ERROR_STOP on

DROP SCHEMA IF EXISTS backfill_stage CASCADE;
CREATE SCHEMA backfill_stage;

CREATE TABLE backfill_stage.consents (
    consent_id        VARCHAR(80)  PRIMARY KEY,
    customer_id       VARCHAR(120) NOT NULL,
    participant_id    VARCHAR(120) NOT NULL,
    purpose           VARCHAR(500) NOT NULL,
    status            VARCHAR(32)  NOT NULL,
    created_at        TIMESTAMPTZ  NOT NULL,
    expires_at        TIMESTAMPTZ  NOT NULL,
    authorized_at     TIMESTAMPTZ,
    revoked_at        TIMESTAMPTZ,
    revocation_reason VARCHAR(500),
    version           BIGINT       NOT NULL
);

CREATE TABLE backfill_stage.consent_scopes (
    consent_id VARCHAR(80) NOT NULL,
    scope      VARCHAR(80) NOT NULL,
    PRIMARY KEY (consent_id, scope)
);

-- Only codes that had not expired at export time are staged (see run-backfill.sh).
CREATE TABLE backfill_stage.authorization_code_grants (
    code                  VARCHAR(128)  PRIMARY KEY,
    client_id             VARCHAR(120)  NOT NULL,
    redirect_uri          VARCHAR(1000) NOT NULL,
    scope                 VARCHAR(1000) NOT NULL,
    consent_id            VARCHAR(80)   NOT NULL,
    code_challenge        VARCHAR(128)  NOT NULL,
    code_challenge_method VARCHAR(16)   NOT NULL,
    issued_at             TIMESTAMPTZ   NOT NULL,
    expires_at            TIMESTAMPTZ   NOT NULL,
    consumed              BOOLEAN       NOT NULL,
    consumed_at           TIMESTAMPTZ,
    version               BIGINT        NOT NULL
);

-- Only sessions that had not expired at export time are staged.
CREATE TABLE backfill_stage.internal_token_sessions (
    jti        VARCHAR(120) PRIMARY KEY,
    subject    VARCHAR(160) NOT NULL,
    issued_at  TIMESTAMPTZ  NOT NULL,
    expires_at TIMESTAMPTZ  NOT NULL,
    active     BOOLEAN      NOT NULL,
    revoked_at TIMESTAMPTZ,
    version    BIGINT       NOT NULL
);

-- Secrets metadata only (masked value and salted hash); the secret never existed in the monolith table.
CREATE TABLE backfill_stage.internal_system_secrets (
    id             UUID         PRIMARY KEY,
    secret_key     VARCHAR(120) NOT NULL UNIQUE,
    masked_value   VARCHAR(256) NOT NULL,
    secret_hash    VARCHAR(256) NOT NULL,
    hash_salt      VARCHAR(128) NOT NULL,
    classification VARCHAR(80)  NOT NULL,
    version_number BIGINT       NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL,
    updated_at     TIMESTAMPTZ  NOT NULL
);

-- Consent -> account bindings exported from the data services' MongoDB
-- (export_mongo_bindings.py). source = <database>.<collection>.
CREATE TABLE backfill_stage.consent_account_bindings (
    source     VARCHAR(160) NOT NULL,
    consent_id VARCHAR(80)  NOT NULL,
    account_id VARCHAR(64)  NOT NULL,
    PRIMARY KEY (source, consent_id, account_id)
);
