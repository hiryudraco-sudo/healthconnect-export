#!/usr/bin/env bash
# Exclusively for temporary GitHub Actions Postgres, never point at Supabase.
set -euo pipefail

: "\${PGHOST:?PGHOST required}"
: "\${PGDATABASE:?PGDATABASE required}"
: "\${PGUSER:?PGUSER required}"
if [[ "$PGDATABASE" != "vitalink_phase_c_test" || "$PGHOST" != "localhost" ]]; then
  echo "Refusing to run tests outside isolated localhost database" >&2
  exit 3
fi
root="$(cd "$(dirname "$0")" && pwd)"
psql -X -v ON_ERROR_STOP=1 -f "$root/postgres_ci_fixture.sql"
psql -X -v ON_ERROR_STOP=1 -f "$root/postgres_ci_assertions.sql"

# Concurrent writers for a NEW day: only one should INSERT, the other NOOP.
psql -X -v ON_ERROR_STOP=1 -c \
  "SELECT vitalink_c_test.ingest('2026-12-29',repeat('1',64),repeat('7',64),
    jsonb_build_array(vitalink_c_test.metric('zepp_daily_steps',555,'2026-12-29')))" \
  > /tmp/vitalink-c-race-1.txt &
pid1=$!
psql -X -v ON_ERROR_STOP=1 -c \
  "SELECT vitalink_c_test.ingest('2026-12-29',repeat('2',64),repeat('7',64),
    jsonb_build_array(vitalink_c_test.metric('zepp_daily_steps',555,'2026-12-29')))" \
  > /tmp/vitalink-c-race-2.txt &
pid2=$!
wait "$pid1"
wait "$pid2"
cat /tmp/vitalink-c-race-1.txt /tmp/vitalink-c-race-2.txt
psql -X -v ON_ERROR_STOP=1 <<'SQL'
DO $$
BEGIN
 IF (SELECT count(*) FROM vitalink_c_test.metric_values
      WHERE measurement_date='2026-12-29') <> 1
 OR (SELECT count(*) FROM vitalink_c_test.metric_events
      WHERE logical_key='vitalink:zepp:2026-12-29:zepp_daily_steps:v1') <> 1
 OR (SELECT count(*) FROM vitalink_c_test.source_revisions
      WHERE measurement_date='2026-12-29') <> 2
 THEN RAISE EXCEPTION 'Concurrent writers inserted duplicate canonical state'; END IF;
END $$;
SQL

psql -X -v ON_ERROR_STOP=1 -c \
  "SELECT measurement_date,count(*) AS canonical_count FROM vitalink_c_test.metric_values GROUP BY 1 ORDER BY 1"
