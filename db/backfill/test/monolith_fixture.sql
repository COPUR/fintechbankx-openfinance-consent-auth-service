-- Fixture with the layout of the monolith's consent_authorization V1
-- (services/openfinance-consent-authorization-service, enterprise-loan-management-system);
-- the Debezium event_outbox is left out because the backfill does not read it.
-- Times are relative to now() so code/session expiry filters stay meaningful.
CREATE SCHEMA consent_authorization;

CREATE TABLE consent_authorization.consents (
    consent_id VARCHAR(80) PRIMARY KEY,
    customer_id VARCHAR(120) NOT NULL,
    participant_id VARCHAR(120) NOT NULL,
    purpose VARCHAR(500) NOT NULL,
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    authorized_at TIMESTAMP WITH TIME ZONE,
    revoked_at TIMESTAMP WITH TIME ZONE,
    revocation_reason VARCHAR(500),
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_consent_expiry CHECK (expires_at > created_at),
    CONSTRAINT chk_consent_status CHECK (status IN ('PENDING', 'AUTHORIZED', 'REVOKED', 'EXPIRED'))
);

CREATE TABLE consent_authorization.consent_scopes (
    consent_id VARCHAR(80) NOT NULL REFERENCES consent_authorization.consents (consent_id) ON DELETE CASCADE,
    scope VARCHAR(80) NOT NULL,
    PRIMARY KEY (consent_id, scope)
);

CREATE TABLE consent_authorization.authorization_code_grants (
    code VARCHAR(128) PRIMARY KEY,
    client_id VARCHAR(120) NOT NULL,
    redirect_uri VARCHAR(1000) NOT NULL,
    scope VARCHAR(1000) NOT NULL,
    consent_id VARCHAR(80) NOT NULL REFERENCES consent_authorization.consents (consent_id),
    code_challenge VARCHAR(128) NOT NULL,
    code_challenge_method VARCHAR(16) NOT NULL,
    issued_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    consumed BOOLEAN NOT NULL DEFAULT FALSE,
    consumed_at TIMESTAMP WITH TIME ZONE,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_authorization_code_expiry CHECK (expires_at > issued_at),
    CONSTRAINT chk_authorization_code_consumption
        CHECK ((consumed = FALSE AND consumed_at IS NULL) OR (consumed = TRUE AND consumed_at IS NOT NULL))
);

CREATE TABLE consent_authorization.internal_token_sessions (
    jti VARCHAR(120) PRIMARY KEY,
    subject VARCHAR(160) NOT NULL,
    issued_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    active BOOLEAN NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_internal_token_expiry CHECK (expires_at > issued_at)
);

CREATE TABLE consent_authorization.internal_system_secrets (
    id UUID PRIMARY KEY,
    secret_key VARCHAR(120) NOT NULL UNIQUE,
    masked_value VARCHAR(256) NOT NULL,
    secret_hash VARCHAR(256) NOT NULL,
    hash_salt VARCHAR(128) NOT NULL,
    classification VARCHAR(80) NOT NULL,
    version_number BIGINT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

-- One consent per status. CONS-PENDING later becomes AUTHORIZED in the rehearsal.
-- CONS-AUTHORIZED expires years ahead so reconcile reports it beyond the 366-day topic retention.
INSERT INTO consent_authorization.consents
    (consent_id, customer_id, participant_id, purpose, status, created_at, expires_at, authorized_at, revoked_at, revocation_reason, version)
VALUES
 ('CONS-PENDING',    'CUST-100', 'TPP-001', 'Account information', 'PENDING',
  TIMESTAMPTZ '2026-09-01 10:00:00+00', TIMESTAMPTZ '2027-09-01 10:00:00+00', NULL, NULL, NULL, 0),
 ('CONS-AUTHORIZED', 'CUST-100', 'TPP-001', 'Account information', 'AUTHORIZED',
  TIMESTAMPTZ '2026-09-02 09:00:00+00', TIMESTAMPTZ '2031-09-02 09:00:00+00', TIMESTAMPTZ '2026-09-02 09:05:30.250+00', NULL, NULL, 1),
 ('CONS-REVOKED',    'CUST-200', 'TPP-002', 'Payments initiation', 'REVOKED',
  TIMESTAMPTZ '2026-08-01 08:00:00+00', TIMESTAMPTZ '2027-08-01 08:00:00+00', TIMESTAMPTZ '2026-08-01 08:01:00+00',
  TIMESTAMPTZ '2026-08-15 12:00:00+00', 'Customer request', 2),
 ('CONS-EXPIRED',    'CUST-200', 'TPP-001', 'Account information', 'EXPIRED',
  TIMESTAMPTZ '2025-01-01 00:00:00+00', TIMESTAMPTZ '2025-07-01 00:00:00+00', TIMESTAMPTZ '2025-01-01 00:10:00+00', NULL, NULL, 2),
 -- Corporate consents with ReadBalances; whatever their entitlement (Mongo), they migrate masked.
 ('CONS-CORP-FULL',       'CUST-400', 'TPP-004', 'Treasury', 'AUTHORIZED',
  TIMESTAMPTZ '2026-09-20 09:00:00+00', TIMESTAMPTZ '2026-12-15 09:00:00+00', TIMESTAMPTZ '2026-09-20 09:01:00+00', NULL, NULL, 1),
 ('CONS-CORP-RESTRICTED', 'CUST-400', 'TPP-004', 'Treasury', 'AUTHORIZED',
  TIMESTAMPTZ '2026-09-20 09:00:00+00', TIMESTAMPTZ '2026-12-15 09:00:00+00', TIMESTAMPTZ '2026-09-20 09:02:00+00', NULL, NULL, 1),
 ('CONS-CORP-BLANK',      'CUST-400', 'TPP-004', 'Treasury', 'AUTHORIZED',
  TIMESTAMPTZ '2026-09-20 09:00:00+00', TIMESTAMPTZ '2026-12-15 09:00:00+00', TIMESTAMPTZ '2026-09-20 09:03:00+00', NULL, NULL, 1);

INSERT INTO consent_authorization.consent_scopes (consent_id, scope) VALUES
 ('CONS-PENDING', 'ReadAccounts'), ('CONS-PENDING', 'ReadBalances'),
 ('CONS-AUTHORIZED', 'ReadTransactions'), ('CONS-AUTHORIZED', 'ReadAccounts'),
 ('CONS-REVOKED', 'InitiatePayments'),
 ('CONS-EXPIRED', 'ReadAccounts'),
 ('CONS-CORP-FULL', 'ReadAccounts'), ('CONS-CORP-FULL', 'ReadBalances'),
 ('CONS-CORP-RESTRICTED', 'ReadAccounts'), ('CONS-CORP-RESTRICTED', 'ReadBalances'),
 ('CONS-CORP-BLANK', 'ReadAccounts'), ('CONS-CORP-BLANK', 'ReadBalances');

-- Codes: usable (copied), already consumed (not copied), expired (not exported),
-- and one usable code that the rehearsal consumes in the monolith after run 1.
INSERT INTO consent_authorization.authorization_code_grants
    (code, client_id, redirect_uri, scope, consent_id, code_challenge, code_challenge_method, issued_at, expires_at, consumed, consumed_at, version)
VALUES
 ('code-usable',   'TPP-001', 'https://tpp.example/cb', 'ReadAccounts', 'CONS-AUTHORIZED', 'challenge-1', 'S256',
  now() - interval '1 minute', now() + interval '1 hour', FALSE, NULL, 0),
 ('code-to-consume', 'TPP-001', 'https://tpp.example/cb', 'ReadAccounts', 'CONS-AUTHORIZED', 'challenge-2', 'S256',
  now() - interval '1 minute', now() + interval '1 hour', FALSE, NULL, 0),
 ('code-consumed', 'TPP-001', 'https://tpp.example/cb', 'ReadAccounts', 'CONS-AUTHORIZED', 'challenge-3', 'S256',
  now() - interval '2 minutes', now() + interval '1 hour', TRUE, now() - interval '1 minute', 1),
 ('code-expired',  'TPP-001', 'https://tpp.example/cb', 'ReadAccounts', 'CONS-AUTHORIZED', 'challenge-4', 'S256',
  now() - interval '2 hours', now() - interval '1 hour', FALSE, NULL, 0);

INSERT INTO consent_authorization.internal_token_sessions (jti, subject, issued_at, expires_at, active, revoked_at, version) VALUES
 ('jti-active',  'ops-user', now() - interval '5 minutes', now() + interval '1 hour', TRUE, NULL, 0),
 ('jti-revoked', 'ops-user', now() - interval '5 minutes', now() + interval '1 hour', FALSE, now() - interval '1 minute', 1),
 ('jti-expired', 'ops-user', now() - interval '3 hours', now() - interval '2 hours', TRUE, NULL, 0);

INSERT INTO consent_authorization.internal_system_secrets
    (id, secret_key, masked_value, secret_hash, hash_salt, classification, version_number, created_at, updated_at)
VALUES
 ('5e9f8d1c-0000-4000-8000-000000000001', 'partner-api', '****abcd', 'fixture-hash-v1', 'fixture-salt-1', 'CONFIDENTIAL', 1,
  TIMESTAMPTZ '2026-01-01 00:00:00+00', TIMESTAMPTZ '2026-01-01 00:00:00+00');
