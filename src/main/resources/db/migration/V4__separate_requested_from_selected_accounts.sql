-- A TPP only requests accounts; the PSU selects the accounts a consent covers
-- when authorizing (Consent#authorize). consent_accounts now holds that PSU
-- selection only, and an empty set means no account access.
--
-- Rows written to consent_accounts before this migration came from the TPP's
-- create request and were never confirmed by the PSU or checked for ownership.
-- They move to consent_requested_accounts, so they no longer grant access; an
-- affected AUTHORIZED consent covers no accounts (its selection cannot be
-- changed once authorized), so the TPP has to request a new consent.
-- (Monolith consents carried no bindings in PostgreSQL; their PSU-made bindings
-- are backfilled from the data services' Mongo collections, see db/backfill.)

CREATE TABLE consent_requested_accounts (
    consent_id VARCHAR(80) NOT NULL REFERENCES consents (consent_id) ON DELETE CASCADE,
    account_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (consent_id, account_id)
);

INSERT INTO consent_requested_accounts (consent_id, account_id)
SELECT consent_id, account_id FROM consent_accounts;

DELETE FROM consent_accounts;

COMMENT ON TABLE consent_accounts IS 'Accounts the PSU selected when authorizing; no rows = no account access.';
COMMENT ON TABLE consent_requested_accounts IS 'Accounts the TPP requested at creation; not a grant.';
