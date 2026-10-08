-- Step 2 of the consent data split: merge the staged monolith rows into the
-- service's own tables and enqueue one current-state event per migrated
-- consent. Run by run-backfill.sh against the CONSENT SERVICE database
-- (db_of_consent_authorization_<env>) after Flyway created
-- sc_of_consent_authorization. Re-runnable: rows that changed in the monolith
-- since the last run are updated (UPSERT), unchanged rows are left alone.
--
-- Merge rules (see docs/migration/RUNBOOK-EXTRACT-of-consent_authorization.md):
--   consents          UPSERT when the service row is older (lower version) or
--                     differs at the same version. A row the service already
--                     moved past (higher version) is never overwritten.
--   consent_scopes    insert only; scopes are fixed when a consent is created.
--   codes             only unexpired codes are staged; unconsumed ones are
--                     inserted, and a code consumed in the monolith is marked
--                     consumed here. A consumed code is never made usable again.
--   token sessions    only unexpired sessions are staged; same one-way rule for
--                     revocation (active -> revoked, never back).
--   secrets metadata  UPSERT on secret_key when version_number is newer.
--   outbox_event      one event per consent whose service row now equals the
--                     monolith row; topic/eventType by status; eventId is
--                     md5('elms-consent-backfill:' || consent_id || ':' || status)::uuid,
--                     so a re-run adds nothing and a later status adds one event.

\set ON_ERROR_STOP on

BEGIN;

SET LOCAL search_path = sc_of_consent_authorization;

-- java.time.Instant#toString shape (UTC, Z suffix, 0/3/6 fraction digits), so
-- backfilled envelopes are byte-compatible with ConsentEventEnvelopeFactory.
CREATE OR REPLACE FUNCTION backfill_stage.iso_instant(ts TIMESTAMPTZ) RETURNS TEXT
LANGUAGE sql IMMUTABLE AS $$
  SELECT CASE
           WHEN ts IS NULL THEN NULL
           WHEN extract(microseconds FROM ts)::bigint % 1000000 = 0
             THEN to_char(ts AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"')
           WHEN extract(microseconds FROM ts)::bigint % 1000 = 0
             THEN to_char(ts AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.MS"Z"')
           ELSE to_char(ts AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
         END
$$;

INSERT INTO consents AS t (
    consent_id, customer_id, participant_id, purpose, status, created_at, expires_at,
    authorized_at, revoked_at, revocation_reason, version)
SELECT s.consent_id, s.customer_id, s.participant_id, s.purpose, s.status, s.created_at, s.expires_at,
       s.authorized_at, s.revoked_at, s.revocation_reason, s.version
  FROM backfill_stage.consents s
ON CONFLICT (consent_id) DO UPDATE
   SET customer_id       = excluded.customer_id,
       participant_id    = excluded.participant_id,
       purpose           = excluded.purpose,
       status            = excluded.status,
       created_at        = excluded.created_at,
       expires_at        = excluded.expires_at,
       authorized_at     = excluded.authorized_at,
       revoked_at        = excluded.revoked_at,
       revocation_reason = excluded.revocation_reason,
       version           = excluded.version
 WHERE t.version < excluded.version
    OR (t.version = excluded.version
        AND (t.customer_id, t.participant_id, t.purpose, t.status, t.created_at, t.expires_at,
             t.authorized_at, t.revoked_at, t.revocation_reason)
            IS DISTINCT FROM
            (excluded.customer_id, excluded.participant_id, excluded.purpose, excluded.status,
             excluded.created_at, excluded.expires_at, excluded.authorized_at, excluded.revoked_at,
             excluded.revocation_reason));

INSERT INTO consent_scopes (consent_id, scope)
SELECT sc.consent_id, sc.scope
  FROM backfill_stage.consent_scopes sc
  JOIN consents c ON c.consent_id = sc.consent_id
ON CONFLICT (consent_id, scope) DO NOTHING;

INSERT INTO authorization_code_grants AS t (
    code, client_id, redirect_uri, scope, consent_id, code_challenge, code_challenge_method,
    issued_at, expires_at, consumed, consumed_at, version)
SELECT g.code, g.client_id, g.redirect_uri, g.scope, g.consent_id, g.code_challenge, g.code_challenge_method,
       g.issued_at, g.expires_at, g.consumed, g.consumed_at, g.version
  FROM backfill_stage.authorization_code_grants g
  JOIN consents c ON c.consent_id = g.consent_id
 WHERE NOT g.consumed
    OR EXISTS (SELECT 1 FROM authorization_code_grants e WHERE e.code = g.code)
ON CONFLICT (code) DO UPDATE
   SET consumed    = excluded.consumed,
       consumed_at = excluded.consumed_at,
       version     = greatest(t.version, excluded.version)
 WHERE NOT t.consumed
   AND excluded.consumed;

INSERT INTO internal_token_sessions AS t (jti, subject, issued_at, expires_at, active, revoked_at, version)
SELECT ts.jti, ts.subject, ts.issued_at, ts.expires_at, ts.active, ts.revoked_at, ts.version
  FROM backfill_stage.internal_token_sessions ts
 WHERE ts.active
    OR EXISTS (SELECT 1 FROM internal_token_sessions e WHERE e.jti = ts.jti)
ON CONFLICT (jti) DO UPDATE
   SET active     = FALSE,
       revoked_at = coalesce(excluded.revoked_at, now()),
       version    = greatest(t.version, excluded.version)
 WHERE t.active
   AND NOT excluded.active;

INSERT INTO internal_system_secrets AS t (
    id, secret_key, masked_value, secret_hash, hash_salt, classification, version_number, created_at, updated_at)
SELECT s.id, s.secret_key, s.masked_value, s.secret_hash, s.hash_salt, s.classification, s.version_number,
       s.created_at, s.updated_at
  FROM backfill_stage.internal_system_secrets s
ON CONFLICT (secret_key) DO UPDATE
   SET masked_value   = excluded.masked_value,
       secret_hash    = excluded.secret_hash,
       hash_salt      = excluded.hash_salt,
       classification = excluded.classification,
       version_number = excluded.version_number,
       updated_at     = excluded.updated_at
 WHERE t.version_number < excluded.version_number;

-- One current-state fact per migrated consent, in the envelope of
-- api/asyncapi/svc-of-consent-authorization.yaml. Correlation ids start with
-- 'backfill:' so OutboxRelay sends no x-fapi-interaction-id for them.
WITH migrated AS (
    SELECT c.*,
           CASE c.status WHEN 'PENDING' THEN 'created' ELSE lower(c.status) END AS fact,
           md5('elms-consent-backfill:' || c.consent_id || ':' || c.status)::uuid AS event_id,
           CASE c.status
                WHEN 'AUTHORIZED' THEN coalesce(c.authorized_at, c.created_at)
                WHEN 'REVOKED'    THEN coalesce(c.revoked_at, c.created_at)
                WHEN 'EXPIRED'    THEN c.expires_at
                ELSE c.created_at
           END AS occurred_at,
           'backfill:elms-consent:' || c.consent_id AS correlation_id
      FROM consents c
      JOIN backfill_stage.consents s
        ON s.consent_id = c.consent_id AND s.version = c.version AND s.status = c.status
)
INSERT INTO outbox_event (
    event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic, payload,
    correlation_id, occurred_at)
SELECT m.event_id,
       'Consent',
       m.consent_id,
       m.version,
       'OpenFinance.Consent.' || initcap(m.fact) || '.v1',
       'evt.of.consent.' || m.fact || '.v1',
       jsonb_build_object(
           'eventId',          m.event_id::text,
           'eventType',        'OpenFinance.Consent.' || initcap(m.fact) || '.v1',
           'occurredAt',       backfill_stage.iso_instant(m.occurred_at),
           'aggregateId',      m.consent_id,
           'aggregateVersion', m.version,
           'correlationId',    m.correlation_id,
           'causationId',      NULL,
           'producer',         'svc-of-consent-authorization',
           'data', jsonb_build_object(
               'consentId',     m.consent_id,
               'participantId', m.participant_id,
               'customerId',    m.customer_id,
               'scopes',        coalesce((SELECT jsonb_agg(sc.scope ORDER BY sc.scope)
                                            FROM consent_scopes sc WHERE sc.consent_id = m.consent_id), '[]'::jsonb),
               'accountIds',    coalesce((SELECT jsonb_agg(a.account_id ORDER BY a.account_id)
                                            FROM consent_accounts a WHERE a.consent_id = m.consent_id), '[]'::jsonb),
               'purpose',       m.purpose,
               'status',        m.status,
               'expiresAt',     backfill_stage.iso_instant(m.expires_at),
               'createdAt',     backfill_stage.iso_instant(m.created_at),
               'authorizedAt',  backfill_stage.iso_instant(m.authorized_at),
               'revokedAt',     backfill_stage.iso_instant(m.revoked_at))),
       m.correlation_id,
       m.occurred_at
  FROM migrated m
ON CONFLICT (event_id) DO NOTHING;

COMMIT;
