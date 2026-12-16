-- svc-of-consent-authorization owns schema sc_of_consent_authorization in
-- db_of_consent_authorization_<env>. Flyway runs with default-schema set to it,
-- so table names are unqualified. Derived from the monolith's
-- consent_authorization V1 (enterprise-loan-management-system), plus the
-- optional consent -> account binding (consent_accounts).

CREATE TABLE consents (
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
    version           BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ck_consent_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_consent_status CHECK (status IN ('PENDING', 'AUTHORIZED', 'REVOKED', 'EXPIRED'))
);

CREATE INDEX ix_consents_customer_created ON consents (customer_id, created_at DESC);
CREATE INDEX ix_consents_participant_status ON consents (participant_id, status);

CREATE TABLE consent_scopes (
    consent_id VARCHAR(80) NOT NULL REFERENCES consents (consent_id) ON DELETE CASCADE,
    scope      VARCHAR(80) NOT NULL,
    PRIMARY KEY (consent_id, scope)
);

-- Accounts a consent is restricted to. No rows = no account-level binding.
-- Holds internal account ids only, never raw account numbers (IBAN/PAN).
CREATE TABLE consent_accounts (
    consent_id VARCHAR(80) NOT NULL REFERENCES consents (consent_id) ON DELETE CASCADE,
    account_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (consent_id, account_id)
);

CREATE TABLE authorization_code_grants (
    code                  VARCHAR(128)  PRIMARY KEY,
    client_id             VARCHAR(120)  NOT NULL,
    redirect_uri          VARCHAR(1000) NOT NULL,
    scope                 VARCHAR(1000) NOT NULL,
    consent_id            VARCHAR(80)   NOT NULL REFERENCES consents (consent_id),
    code_challenge        VARCHAR(128)  NOT NULL,
    code_challenge_method VARCHAR(16)   NOT NULL,
    issued_at             TIMESTAMPTZ   NOT NULL,
    expires_at            TIMESTAMPTZ   NOT NULL,
    consumed              BOOLEAN       NOT NULL DEFAULT FALSE,
    consumed_at           TIMESTAMPTZ,
    version               BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ck_authorization_code_expiry CHECK (expires_at > issued_at),
    CONSTRAINT ck_authorization_code_consumption
        CHECK ((consumed = FALSE AND consumed_at IS NULL) OR (consumed = TRUE AND consumed_at IS NOT NULL))
);

CREATE INDEX ix_authorization_codes_expiry ON authorization_code_grants (expires_at);
CREATE INDEX ix_authorization_codes_consent ON authorization_code_grants (consent_id);

CREATE TABLE internal_token_sessions (
    jti        VARCHAR(120) PRIMARY KEY,
    subject    VARCHAR(160) NOT NULL,
    issued_at  TIMESTAMPTZ  NOT NULL,
    expires_at TIMESTAMPTZ  NOT NULL,
    active     BOOLEAN      NOT NULL,
    revoked_at TIMESTAMPTZ,
    version    BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ck_internal_token_expiry CHECK (expires_at > issued_at)
);

CREATE INDEX ix_internal_token_subject_active ON internal_token_sessions (subject, active, expires_at);

-- Secrets metadata only: masked value plus salted hash, never the secret itself.
CREATE TABLE internal_system_secrets (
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
