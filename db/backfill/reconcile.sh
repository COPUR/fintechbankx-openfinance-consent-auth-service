#!/usr/bin/env bash
# Runs 03_reconcile.sql against the consent service database and prints the
# findings. Idempotent and read-only: run it as often as needed while
# backfill_stage exists (it is dropped only by 04_drop_stage.sql).
#
#   db/backfill/reconcile.sh <consent-service-conninfo>
#
# Exit 0 when no finding has kind "fail", 1 otherwise.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "usage: $0 <consent-service-conninfo>" >&2
  exit 2
fi
here="$(cd "$(dirname "$0")" && pwd)"

echo "Reconciling..."
report="$(psql -X -q -At -v ON_ERROR_STOP=1 "$1" -f "$here/03_reconcile.sql" | sed '/^SET$/d')"
echo "$report" | sed 's/^/  /'
if echo "$report" | grep -q '^fail|'; then
  echo "RECONCILIATION FAILED: $(echo "$report" | grep -c '^fail|') finding(s) of kind fail" >&2
  exit 1
fi
echo "Backfill reconciled."
