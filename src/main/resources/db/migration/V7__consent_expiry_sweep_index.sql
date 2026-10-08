-- Scheduled consent expiry sweep (ConsentExpiryConfiguration): finds PENDING or
-- AUTHORIZED consents with expires_at <= now, oldest first, FOR UPDATE SKIP LOCKED.
-- Partial index so the sweep reads only open consents.
CREATE INDEX ix_consents_expiry_due ON consents (expires_at) WHERE status IN ('PENDING', 'AUTHORIZED');
