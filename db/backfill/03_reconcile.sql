-- Step 3 of the consent data split, run by run-backfill.sh against the CONSENT
-- SERVICE database while backfill_stage still holds the monolith export.
-- Row 1 is a fingerprint of the monolith consents, row 2 the same fingerprint
-- over the service rows with those ids; they must be equal. Any further row
-- names an invariant break (expect none).

\set ON_ERROR_STOP on

SET search_path = sc_of_consent_authorization;

SELECT 'monolith' AS side, count(*) AS consents,
       count(*) FILTER (WHERE status = 'AUTHORIZED') AS authorized,
       coalesce(md5(string_agg(consent_id || '|' || status || '|' || version, ',' ORDER BY consent_id)), '-') AS fingerprint
  FROM backfill_stage.consents;

SELECT 'service' AS side, count(*) AS consents,
       count(*) FILTER (WHERE c.status = 'AUTHORIZED') AS authorized,
       coalesce(md5(string_agg(c.consent_id || '|' || c.status || '|' || c.version, ',' ORDER BY c.consent_id)), '-') AS fingerprint
  FROM consents c
  JOIN backfill_stage.consents s ON s.consent_id = c.consent_id
 WHERE c.version = s.version;

-- Invariant breaks.
SELECT 'missing-scope' AS problem, sc.consent_id || ':' || sc.scope AS id
  FROM backfill_stage.consent_scopes sc
 WHERE NOT EXISTS (SELECT 1 FROM consent_scopes t WHERE t.consent_id = sc.consent_id AND t.scope = sc.scope)
UNION ALL
SELECT 'missing-current-event', c.consent_id
  FROM consents c
  JOIN backfill_stage.consents s ON s.consent_id = c.consent_id AND s.version = c.version
 WHERE NOT EXISTS (SELECT 1 FROM outbox_event o
                    WHERE o.event_id = md5('elms-consent-backfill:' || c.consent_id || ':' || c.status)::uuid)
UNION ALL
SELECT 'code-usable-here-but-consumed-in-monolith', g.code
  FROM backfill_stage.authorization_code_grants g
  JOIN authorization_code_grants t ON t.code = g.code
 WHERE g.consumed AND NOT t.consumed
UNION ALL
SELECT 'session-active-here-but-revoked-in-monolith', ts.jti
  FROM backfill_stage.internal_token_sessions ts
  JOIN internal_token_sessions t ON t.jti = ts.jti
 WHERE NOT ts.active AND t.active
UNION ALL
SELECT 'missing-secret-metadata', s.secret_key
  FROM backfill_stage.internal_system_secrets s
 WHERE NOT EXISTS (SELECT 1 FROM internal_system_secrets t
                    WHERE t.secret_key = s.secret_key AND t.version_number >= s.version_number);
