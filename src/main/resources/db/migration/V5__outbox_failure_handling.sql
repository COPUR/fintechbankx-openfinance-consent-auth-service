-- Outbox failure handling (additive). attempts and last_error already exist (V2).
--   status           PENDING -> PUBLISHED, or PARKED when the row cannot be sent.
--   next_attempt_at  backoff for retryable failures (broker unavailable, timeouts).
--   first_failed_at  start of the current run of failures; a retryable failure
--                    parks the row only after openfinance.outbox.relay.park-after
--                    (default 24 h) of continuous failure.
--   parked_at        when the row was parked. Non-retryable failures (record too
--                    large, serialization, invalid topic, topic authorization) park
--                    at once.
-- While a row is pending in backoff or parked, later rows of the same consent
-- (aggregate_id) are held back, so consumers never see events out of order.
-- Operators replay a parked row with:
--   UPDATE outbox_event SET status = 'PENDING', next_attempt_at = NULL,
--          first_failed_at = NULL, parked_at = NULL WHERE event_id = '<id>';

ALTER TABLE outbox_event ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'PENDING';
ALTER TABLE outbox_event ADD COLUMN next_attempt_at TIMESTAMPTZ;
ALTER TABLE outbox_event ADD COLUMN first_failed_at TIMESTAMPTZ;
ALTER TABLE outbox_event ADD COLUMN parked_at TIMESTAMPTZ;

UPDATE outbox_event SET status = 'PUBLISHED' WHERE published_at IS NOT NULL;

ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_status CHECK (status IN ('PENDING', 'PUBLISHED', 'PARKED'));
ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_published_status
    CHECK ((status = 'PUBLISHED') = (published_at IS NOT NULL));
ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_parked_status
    CHECK ((status = 'PARKED') = (parked_at IS NOT NULL));

CREATE INDEX ix_outbox_open_by_aggregate ON outbox_event (aggregate_id, created_seq) WHERE status <> 'PUBLISHED';
