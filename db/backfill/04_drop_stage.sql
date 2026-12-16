-- Last step of the data split, after cutover step 6 (runbook section 4): drops the
-- staged monolith export. Until then backfill_stage stays so 03_reconcile.sql can be
-- re-run at any time.
\set ON_ERROR_STOP on
DROP SCHEMA IF EXISTS backfill_stage CASCADE;
