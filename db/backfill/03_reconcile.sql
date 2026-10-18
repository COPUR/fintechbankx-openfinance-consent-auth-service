-- Step 3 of the consent data split: compares backfill_stage (the monolith
-- export) with the service rows. Read-only and idempotent: it can be re-run any
-- number of times (run-backfill.sh keeps backfill_stage until
-- 04_drop_stage.sql), also after the service has started taking writes.
--
-- Output: one row per finding, "<kind>|<problem>|<id>".
--   kind = info   reported, does not fail the run
--   kind = fail   run-backfill.sh exits 1 (and so does verify-backfill.sh)
-- The first row is always the summary:
--   info|summary|staged=<n> equal=<n> service-ahead=<n> fingerprint-equal=<bool>

\set ON_ERROR_STOP on

SET search_path = sc_of_consent_authorization;

WITH pairs AS (
    SELECT s.consent_id,
           s.version AS monolith_version,
           c.version AS service_version,
           c.status  AS service_status,
           c.consent_id IS NULL AS missing,
           (s.customer_id, s.participant_id, s.purpose, s.status, s.created_at, s.expires_at,
            s.authorized_at, s.revoked_at, s.revocation_reason)
             IS NOT DISTINCT FROM
           (c.customer_id, c.participant_id, c.purpose, c.status, c.created_at, c.expires_at,
            c.authorized_at, c.revoked_at, c.revocation_reason) AS same_content
      FROM backfill_stage.consents s
      LEFT JOIN consents c ON c.consent_id = s.consent_id
),
classified AS (
    SELECT p.*,
           CASE
             WHEN missing THEN 'missing-in-service'
             WHEN service_version = monolith_version AND same_content THEN 'equal'
             WHEN service_version = monolith_version THEN 'conflict-same-version-different-content'
             WHEN service_version > monolith_version THEN 'service-ahead'
             WHEN service_status IN ('REVOKED', 'EXPIRED') THEN 'conflict-terminal-state-kept'
             ELSE 'monolith-ahead-not-merged'
           END AS class
      FROM pairs p
),
fingerprints AS (
    -- Over the consents both sides agree on (service-ahead rows are the service's own writes).
    SELECT md5(coalesce(string_agg(s.consent_id || '|' || s.status || '|' || s.version, ',' ORDER BY s.consent_id), '')) AS monolith,
           md5(coalesce(string_agg(c.consent_id || '|' || c.status || '|' || c.version, ',' ORDER BY c.consent_id), '')) AS service
      FROM classified k
      JOIN backfill_stage.consents s ON s.consent_id = k.consent_id
      JOIN consents c ON c.consent_id = k.consent_id
     WHERE k.class = 'equal'
)
SELECT kind, problem, id FROM (
    SELECT 0 AS ord, 'info' AS kind, 'summary' AS problem,
           'staged=' || (SELECT count(*) FROM classified)
           || ' equal=' || (SELECT count(*) FROM classified WHERE class = 'equal')
           || ' service-ahead=' || (SELECT count(*) FROM classified WHERE class = 'service-ahead')
           || ' fingerprint-equal=' || (SELECT (monolith = service)::text FROM fingerprints) AS id
    UNION ALL
    SELECT 1, CASE WHEN class = 'service-ahead' THEN 'info' ELSE 'fail' END, class, consent_id
      FROM classified WHERE class <> 'equal'
    UNION ALL
    SELECT 2, 'fail', 'missing-scope', sc.consent_id || ':' || sc.scope
      FROM backfill_stage.consent_scopes sc
     WHERE NOT EXISTS (SELECT 1 FROM consent_scopes t WHERE t.consent_id = sc.consent_id AND t.scope = sc.scope)
    UNION ALL
    SELECT 3, 'fail', 'missing-current-event', k.consent_id
      FROM classified k
      JOIN consents c ON c.consent_id = k.consent_id
     WHERE k.class = 'equal'
       AND NOT EXISTS (SELECT 1 FROM outbox_event o
                        WHERE o.event_id = md5('elms-consent-backfill:' || c.consent_id || ':' || c.status)::uuid)
    UNION ALL
    SELECT 4, 'fail', 'binding-sources-disagree', b.consent_id
      FROM (SELECT consent_id, source, array_agg(account_id ORDER BY account_id) AS accounts
              FROM backfill_stage.consent_account_bindings GROUP BY consent_id, source) b
     GROUP BY b.consent_id
    HAVING count(DISTINCT b.accounts) > 1
    UNION ALL
    -- A PENDING consent's binding is only a request; any other status must hold it as the grant.
    SELECT 5, 'fail', 'binding-not-migrated', k.consent_id
      FROM classified k
      JOIN consents c ON c.consent_id = k.consent_id
     WHERE k.class = 'equal'
       AND EXISTS (SELECT 1 FROM backfill_stage.consent_account_bindings b WHERE b.consent_id = k.consent_id)
       AND (CASE WHEN c.status = 'PENDING'
                 THEN (SELECT array_agg(DISTINCT account_id ORDER BY account_id) FROM consent_requested_accounts r
                        WHERE r.consent_id = k.consent_id)
                 ELSE (SELECT array_agg(DISTINCT account_id ORDER BY account_id) FROM consent_accounts a
                        WHERE a.consent_id = k.consent_id) END)
           IS DISTINCT FROM
           (SELECT array_agg(DISTINCT account_id ORDER BY account_id) FROM backfill_stage.consent_account_bindings b
             WHERE b.consent_id = k.consent_id)
       AND NOT EXISTS (SELECT 1 FROM (SELECT source, array_agg(account_id ORDER BY account_id) AS accounts
                                        FROM backfill_stage.consent_account_bindings WHERE consent_id = k.consent_id
                                       GROUP BY source) d HAVING count(DISTINCT d.accounts) > 1)
    UNION ALL
    -- Only the current-state event: an earlier one (Created while PENDING) rightly carries no accounts.
    SELECT 6, 'fail', 'event-accounts-differ-from-binding', o.aggregate_id
      FROM outbox_event o
      JOIN consents c ON c.consent_id = o.aggregate_id
     WHERE o.correlation_id LIKE 'backfill:%'
       AND o.event_id = md5('elms-consent-backfill:' || c.consent_id || ':' || c.status)::uuid
       AND o.payload->'data'->'accountIds' IS DISTINCT FROM
           coalesce((SELECT jsonb_agg(a.account_id ORDER BY a.account_id) FROM consent_accounts a
                      WHERE a.consent_id = o.aggregate_id), '[]'::jsonb)
       AND EXISTS (SELECT 1 FROM classified k WHERE k.consent_id = o.aggregate_id AND k.class = 'equal')
    UNION ALL
    -- Decision 4: a migrated consent never carries the full-balances grant; only the
    -- customer's explicit grant at authorization in this service sets it.
    SELECT 6, 'fail', 'full-balances-on-migrated-consent', k.consent_id
      FROM classified k
      JOIN consents c ON c.consent_id = k.consent_id
     WHERE k.class = 'equal'
       AND c.full_balances_granted IS DISTINCT FROM false
    UNION ALL
    SELECT 6, 'fail', 'event-full-balances-differs-from-consent', o.aggregate_id
      FROM outbox_event o
      JOIN consents c ON c.consent_id = o.aggregate_id
     WHERE o.correlation_id LIKE 'backfill:%'
       AND o.event_id = md5('elms-consent-backfill:' || c.consent_id || ':' || c.status)::uuid
       AND o.payload->'data'->'fullBalancesGranted' IS DISTINCT FROM to_jsonb(c.full_balances_granted)
       AND EXISTS (SELECT 1 FROM classified k WHERE k.consent_id = o.aggregate_id AND k.class = 'equal')
    UNION ALL
    -- "PSU authorises both": VRP control parameters and bulk file declarations exist only
    -- for consents a participant created in this service; a migrated consent has neither,
    -- and neither does its backfilled event (absent keys, not null).
    SELECT 6, 'fail', 'payment-controls-on-migrated-consent', k.consent_id
      FROM classified k
      JOIN consents c ON c.consent_id = k.consent_id
     WHERE k.class = 'equal'
       AND (c.vrp_maximum_individual_amount IS NOT NULL OR c.vrp_currency IS NOT NULL
            OR c.vrp_valid_from IS NOT NULL OR c.vrp_valid_to IS NOT NULL
            OR c.bulk_file_hash IS NOT NULL OR c.bulk_file_type IS NOT NULL OR c.bulk_transaction_count IS NOT NULL
            OR c.bulk_control_sum IS NOT NULL OR c.bulk_currency IS NOT NULL)
    UNION ALL
    SELECT 6, 'fail', 'event-payment-controls-on-migrated-consent', o.aggregate_id
      FROM outbox_event o
     WHERE o.correlation_id LIKE 'backfill:%'
       AND (o.payload->'data' ? 'vrpControlParameters' OR o.payload->'data' ? 'bulkFileDeclaration')
    UNION ALL
    SELECT 7, 'info', 'binding-for-unknown-consent', b.consent_id
      FROM (SELECT DISTINCT consent_id FROM backfill_stage.consent_account_bindings) b
     WHERE NOT EXISTS (SELECT 1 FROM backfill_stage.consents s WHERE s.consent_id = b.consent_id)
    UNION ALL
    SELECT 8, 'info', 'account-scope-without-binding', k.consent_id
      FROM classified k
      JOIN consents c ON c.consent_id = k.consent_id
     WHERE k.class = 'equal'
       AND c.status <> 'PENDING'
       AND EXISTS (SELECT 1 FROM consent_scopes sc WHERE sc.consent_id = k.consent_id
                      AND upper(regexp_replace(sc.scope, '[^A-Za-z0-9]', '', 'g')) IN ('READACCOUNTS', 'READBALANCES', 'READTRANSACTIONS', 'READBENEFICIARIES',
                                       'READDIRECTDEBITS', 'READSTANDINGORDERS', 'READPARTIES',
                                       'READSCHEDULEDPAYMENTS', 'READMETADATA'))
       AND NOT EXISTS (SELECT 1 FROM consent_accounts a WHERE a.consent_id = k.consent_id)
    UNION ALL
    -- Topic retention is 366 days; a migrated consent active beyond that needs the
    -- retention raised until it expires (runbook section 4) or a re-published event.
    SELECT 9, 'info', 'active-beyond-topic-retention', c.consent_id || ' expires ' || c.expires_at::date
      FROM consents c
      JOIN backfill_stage.consents s ON s.consent_id = c.consent_id
     WHERE c.status IN ('PENDING', 'AUTHORIZED') AND c.expires_at > now() + interval '366 days'
    UNION ALL
    SELECT 10, 'fail', 'code-usable-here-but-consumed-in-monolith', g.code
      FROM backfill_stage.authorization_code_grants g
      JOIN authorization_code_grants t ON t.code = g.code
     WHERE g.consumed AND NOT t.consumed
    UNION ALL
    SELECT 11, 'fail', 'session-active-here-but-revoked-in-monolith', ts.jti
      FROM backfill_stage.internal_token_sessions ts
      JOIN internal_token_sessions t ON t.jti = ts.jti
     WHERE NOT ts.active AND t.active
    UNION ALL
    SELECT 12, 'fail', 'missing-secret-metadata', s.secret_key
      FROM backfill_stage.internal_system_secrets s
     WHERE NOT EXISTS (SELECT 1 FROM internal_system_secrets t
                        WHERE t.secret_key = s.secret_key AND t.version_number >= s.version_number)
    UNION ALL
    SELECT 13, 'fail', 'fingerprint-differs', 'monolith ' || monolith || ' service ' || service
      FROM fingerprints WHERE monolith <> service
) findings
ORDER BY ord, problem, id;
