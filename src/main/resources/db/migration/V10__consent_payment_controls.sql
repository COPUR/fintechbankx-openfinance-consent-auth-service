-- Payment controls the TPP declares when it creates a consent and the customer
-- authorises as declared (owner decision "PSU authorises both", 2026-10-08):
-- VRP control parameters (needs scope INITIATEVRP) or a bulk file declaration
-- (needs scope INITIATEBULKPAYMENTS), never both. Both are optional and fixed from
-- creation: the service writes them once, with the consent row, and never updates them.
--
-- Every existing row, and every consent migrated from the monolith (db/backfill),
-- has neither: all columns NULL and no periodic limits. NULL means "not declared".
-- Amounts are stored at 4 decimal places; the service keeps each amount at its
-- currency's ISO 4217 minor units (at most 15 integer digits, Consent / PaymentAmounts).
-- Codes are stored as the domain's enum names (DAY, HALF_YEAR, CALENDAR, PAIN_001).

ALTER TABLE consents
    ADD COLUMN vrp_maximum_individual_amount NUMERIC(19, 4),
    ADD COLUMN vrp_currency                  VARCHAR(3),
    ADD COLUMN vrp_valid_from                TIMESTAMPTZ,
    ADD COLUMN vrp_valid_to                  TIMESTAMPTZ,
    ADD COLUMN bulk_file_hash                VARCHAR(64),
    ADD COLUMN bulk_file_type                VARCHAR(16),
    ADD COLUMN bulk_transaction_count        INTEGER,
    ADD COLUMN bulk_control_sum              NUMERIC(19, 4),
    ADD COLUMN bulk_currency                 VARCHAR(3),
    ADD CONSTRAINT ck_consent_vrp_all_or_none CHECK (
        (vrp_maximum_individual_amount IS NULL AND vrp_currency IS NULL
             AND vrp_valid_from IS NULL AND vrp_valid_to IS NULL)
        OR (vrp_maximum_individual_amount IS NOT NULL AND vrp_currency IS NOT NULL
             AND vrp_valid_from IS NOT NULL AND vrp_valid_to IS NOT NULL)),
    ADD CONSTRAINT ck_consent_vrp_values CHECK (
        vrp_maximum_individual_amount IS NULL
        OR (vrp_maximum_individual_amount > 0 AND vrp_currency ~ '^[A-Z]{3}$' AND vrp_valid_from < vrp_valid_to)),
    ADD CONSTRAINT ck_consent_bulk_all_or_none CHECK (
        (bulk_file_hash IS NULL AND bulk_file_type IS NULL AND bulk_transaction_count IS NULL
             AND bulk_control_sum IS NULL AND bulk_currency IS NULL)
        OR (bulk_file_hash IS NOT NULL AND bulk_file_type IS NOT NULL AND bulk_transaction_count IS NOT NULL
             AND bulk_control_sum IS NOT NULL AND bulk_currency IS NOT NULL)),
    ADD CONSTRAINT ck_consent_bulk_values CHECK (
        bulk_file_hash IS NULL
        OR (bulk_file_hash ~ '^[0-9a-f]{64}$' AND bulk_file_type IN ('CSV', 'JSON', 'PAIN_001')
            AND bulk_transaction_count >= 1 AND bulk_control_sum > 0 AND bulk_currency ~ '^[A-Z]{3}$')),
    ADD CONSTRAINT ck_consent_one_payment_control CHECK (
        vrp_maximum_individual_amount IS NULL OR bulk_file_hash IS NULL);

-- At most one limit per period type (the primary key); every amount at least the
-- consent's maximum per payment is checked by the service.
CREATE TABLE consent_vrp_periodic_limits (
    consent_id       VARCHAR(80)    NOT NULL REFERENCES consents (consent_id) ON DELETE CASCADE,
    period_type      VARCHAR(16)    NOT NULL,
    period_alignment VARCHAR(16)    NOT NULL,
    amount           NUMERIC(19, 4) NOT NULL,
    PRIMARY KEY (consent_id, period_type),
    CONSTRAINT ck_vrp_period_type CHECK (period_type IN ('DAY', 'WEEK', 'FORTNIGHT', 'MONTH', 'HALF_YEAR', 'YEAR')),
    CONSTRAINT ck_vrp_period_alignment CHECK (period_alignment IN ('CONSENT', 'CALENDAR')),
    CONSTRAINT ck_vrp_period_amount CHECK (amount > 0)
);

COMMENT ON COLUMN consents.vrp_maximum_individual_amount IS
    'VRP maximum per payment declared by the TPP at creation; NULL = no VRP control parameters.';
COMMENT ON COLUMN consents.bulk_file_hash IS
    'SHA-256 (lowercase hex) of the bulk file declared by the TPP at creation; NULL = no bulk file declaration.';
COMMENT ON TABLE consent_vrp_periodic_limits IS
    'Periodic limits of the VRP control parameters declared at creation; fixed once written.';
