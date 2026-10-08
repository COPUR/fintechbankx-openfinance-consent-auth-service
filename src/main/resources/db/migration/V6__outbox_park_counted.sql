-- Platform parked-metric ruling: counter outbox.parked.events
-- (outbox_parked_events_total{exception}) rises once per parked row, for the
-- relay's own payload parks and for operator parks done outside the app
-- (scripts/ops/outbox-park.sh). The relay sets park_counted when it parks a
-- row; an operator park leaves it false and the relay, holding the relay lock
-- (so one replica), counts it once on its next run with exception="OperatorPark"
-- and sets it. A replay resets it to false. Rows parked before V6 count as
-- already counted.

ALTER TABLE outbox_event ADD COLUMN park_counted BOOLEAN NOT NULL DEFAULT false;

UPDATE outbox_event SET park_counted = true WHERE status = 'PARKED';

CREATE INDEX ix_outbox_park_uncounted ON outbox_event (created_seq)
    WHERE status = 'PARKED' AND NOT park_counted;

COMMENT ON COLUMN outbox_event.park_counted IS
    'True once the park was counted in outbox_parked_events_total; reset to false on a replay.';
