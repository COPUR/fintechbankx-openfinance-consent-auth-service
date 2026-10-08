#!/usr/bin/env bash
# Operator path for outbox rows (ADR-021 decision 4). The relay parks a row by
# itself only on a payload error; any other row is parked only by an operator,
# by hand, with the reason recorded. Runbook: docs/migration/RUNBOOK-EXTRACT-of-consent_authorization.md, section 6.
#
#   scripts/ops/outbox-park.sh <consent-service-conninfo> list
#   scripts/ops/outbox-park.sh <consent-service-conninfo> park   <event-id> <reason> [<ticket>]
#   scripts/ops/outbox-park.sh <consent-service-conninfo> replay <event-id> <reason> [<ticket>]
#
# park   PENDING -> PARKED; later events of the same consent wait behind it. park_counted
#        stays false: it is counted once under the relay lock, within about a minute even
#        while the relay is off (OperatorParkCounter; outbox_parked_events_total
#        {exception="OperatorPark"}, platform alert OutboxEventsParked).
# replay PARKED  -> PENDING; the relay sends it (and the consent's later events) again.
#        park_counted is reset to false so a later park is counted again.
# The recorded reason is "<park|replay> by <database user> at <time>: <reason> [<ticket>]";
# the previous reason is kept in last_error on replay. Passwords come from
# PGPASSWORD or ~/.pgpass. Exit 1 when the row is not in the expected state.
set -euo pipefail

usage() { echo "usage: $0 <conninfo> list | park <event-id> <reason> [<ticket>] | replay <event-id> <reason> [<ticket>]" >&2; exit 2; }
[ "$#" -ge 2 ] || usage
conn="$1"; action="$2"
q() { psql -X -q -At -v ON_ERROR_STOP=1 "$conn" "$@"; }

case "$action" in
  list)
    q <<'SQL'
SELECT event_id || '|' || status || '|' || topic || '|' || enqueued_at || '|' || coalesce(parked_reason, '')
  FROM sc_of_consent_authorization.outbox_event
 WHERE status = 'PARKED'
    OR (status = 'PENDING' AND enqueued_at < now() - interval '5 minutes')
 ORDER BY created_seq;
SQL
    ;;
  park|replay)
    [ "$#" -ge 4 ] || usage
    event_id="$3"; reason="$4"; ticket="${5:-}"
    [[ "$event_id" =~ ^[0-9a-fA-F-]{36}$ ]] || { echo "event id must be a UUID" >&2; exit 2; }
    [ -n "${reason// /}" ] || { echo "a reason is required" >&2; exit 2; }
    if [ "$action" = park ]; then
      sql="UPDATE sc_of_consent_authorization.outbox_event
              SET status = 'PARKED', parked_at = now(), park_counted = false,
                  parked_reason = left(format('park by %s at %s: %s %s', current_user, now(), :'reason', :'ticket'), 512)
            WHERE event_id = :'event_id'::uuid AND status = 'PENDING'
        RETURNING event_id;"
    else
      sql="UPDATE sc_of_consent_authorization.outbox_event
              SET status = 'PENDING', parked_at = NULL, park_counted = false,
                  last_error = left(format('replay by %s at %s: %s %s; was parked: %s', current_user, now(),
                                           :'reason', :'ticket', parked_reason), 512),
                  parked_reason = NULL
            WHERE event_id = :'event_id'::uuid AND status = 'PARKED'
        RETURNING event_id;"
    fi
    changed="$(printf '%s\n' "$sql" | q -v event_id="$event_id" -v reason="$reason" -v ticket="$ticket")"
    if [ -z "$changed" ]; then
      echo "no $( [ "$action" = park ] && echo PENDING || echo PARKED ) row with event id $event_id" >&2
      exit 1
    fi
    echo "$action: $changed"
    ;;
  *) usage ;;
esac
