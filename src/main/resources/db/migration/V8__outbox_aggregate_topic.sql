-- One Kafka topic per aggregate (ADR-019): every consent event goes to
-- evt.of.consent.v1, named by its eventType header, instead of the per-event
-- topics evt.of.consent.{created,authorized,revoked,expired}.v1.
-- Rows not yet published (PENDING, PARKED) move to the aggregate topic; published
-- rows keep the topic they were sent to. From now on an unpublished row can only
-- target the aggregate topic, so the relay never writes a per-event topic.

UPDATE outbox_event SET topic = 'evt.of.consent.v1' WHERE status <> 'PUBLISHED';

ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_aggregate_topic
    CHECK (status = 'PUBLISHED' OR topic = 'evt.of.consent.v1');
