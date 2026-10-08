-- Outbox failure handling (additive), ADR-021 decision 4. attempts and last_error
-- already exist (V2).
--   status         PENDING -> PUBLISHED, or PARKED.
--   parked_at      when the row was parked.
--   parked_reason  why: the exception class for a payload error the relay parked
--                  (RecordTooLarge, Serialization, InvalidTopic), or the operator's
--                  reason for a row parked by hand. Any other failure never parks a
--                  row automatically, however long it lasts: the relay stops the
--                  batch without marking anything and retries with backoff.
--   enqueued_at    when the row was written here (occurred_at of a backfilled row is
--                  the monolith's historical event time); drives the
--                  outbox.oldest.pending.age.seconds gauge.
-- While a consent has a parked row its later rows are held back, so consumers
-- never see events out of order. Park and replay by hand with
-- scripts/ops/outbox-park.sh (runbook section 6).

ALTER TABLE outbox_event ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'PENDING';
ALTER TABLE outbox_event ADD COLUMN parked_at TIMESTAMPTZ;
ALTER TABLE outbox_event ADD COLUMN parked_reason VARCHAR(512);
ALTER TABLE outbox_event ADD COLUMN enqueued_at TIMESTAMPTZ NOT NULL DEFAULT now();

UPDATE outbox_event SET status = 'PUBLISHED' WHERE published_at IS NOT NULL;

ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_status CHECK (status IN ('PENDING', 'PUBLISHED', 'PARKED'));
ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_published_status
    CHECK ((status = 'PUBLISHED') = (published_at IS NOT NULL));
ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_parked_status
    CHECK ((status = 'PARKED') = (parked_at IS NOT NULL));
ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_parked_reason
    CHECK (status <> 'PARKED' OR coalesce(length(trim(parked_reason)), 0) > 0);

CREATE INDEX ix_outbox_open_by_aggregate ON outbox_event (aggregate_id, created_seq) WHERE status <> 'PUBLISHED';
