-- Corporate balances stay masked unless the customer explicitly allows full
-- amounts when authorizing the consent (product owner decision; fail closed).
-- Consent#authorize(selection, fullBalances, ...) sets it only for a consent with
-- the READBALANCES scope; it is fixed once the consent is authorized.
--
-- Every existing row gets false (masked). Consents migrated from the monolith get
-- their value from db/backfill, which maps the monolith's corporate entitlement.

ALTER TABLE consents
    ADD COLUMN full_balances_granted BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN consents.full_balances_granted IS
    'True only when the customer explicitly allowed full balance amounts at authorization; false = balances masked.';
