-- Only synthetic test data. Executed against GitHub Actions ephemeral Postgres.
\set ON_ERROR_STOP on
CREATE FUNCTION vitalink_c_test.metric(p_name text, p_value numeric, p_day text DEFAULT '2026-12-28')
RETURNS jsonb LANGUAGE sql IMMUTABLE SET search_path = pg_catalog AS $$
  SELECT jsonb_build_object(
    'logical_key','vitalink:zepp:' || p_day || ':' || p_name || ':v1',
    'metric_name',p_name,'value_numeric',p_value,'unit',
    CASE WHEN p_name LIKE '%_steps' THEN 'steps' ELSE 'min' END,
    'measurement_date',p_day,'source_package','com.huami.watch.hmwatchmanager')
$$;

-- First ingest: two metric inserts.
DO $$
DECLARE r jsonb;
BEGIN
    SELECT vitalink_c_test.ingest(
        '2026-12-28', repeat('a',64), repeat('1',64),
        jsonb_build_array(
            vitalink_c_test.metric('zepp_daily_steps',121),
            vitalink_c_test.metric('zepp_sleep_asleep_minutes',433)
        )
    ) INTO r;
    IF r->>'inserted' <> '2' OR r->>'revised' <> '0' THEN
        RAISE EXCEPTION 'Expected 2 INSERTS, got %', r;
    END IF;
END $$;

-- Reexport changes only raw timestamp, same semantic data.
DO $$
DECLARE r jsonb;
BEGIN
    SELECT vitalink_c_test.ingest(
        '2026-12-28', repeat('b',64), repeat('1',64),
        jsonb_build_array(
            vitalink_c_test.metric('zepp_daily_steps',121),
            vitalink_c_test.metric('zepp_sleep_asleep_minutes',433)
        )
    ) INTO r;
    IF r->>'noop' <> '2' OR r->>'inserted' <> '0' THEN
        RAISE EXCEPTION 'Expected 2 NOOPs, got %', r;
    END IF;
    IF (SELECT count(*) FROM vitalink_c_test.source_revisions) <> 2
       OR (SELECT count(*) FROM vitalink_c_test.metric_events) <> 2 THEN
       RAISE EXCEPTION 'Expected 2 archive refs but no extra audit events';
    END IF;
END $$;

-- One changed value, one retained unchanged.
DO $$
DECLARE r jsonb;
BEGIN
    SELECT vitalink_c_test.ingest(
        '2026-12-28', repeat('c',64), repeat('2',64),
        jsonb_build_array(
            vitalink_c_test.metric('zepp_daily_steps',122),
            vitalink_c_test.metric('zepp_sleep_asleep_minutes',433)
        )
    ) INTO r;
    IF r->>'revised' <> '1' OR r->>'noop' <> '1' THEN
        RAISE EXCEPTION 'Expected revision + noop, got %', r;
    END IF;
    IF (SELECT revision FROM vitalink_c_test.metric_values WHERE metric_name='zepp_daily_steps') <> 2
       OR (SELECT revision FROM vitalink_c_test.metric_values WHERE metric_name='zepp_sleep_asleep_minutes') <> 1
       OR (SELECT count(*) FROM vitalink_c_test.metric_events) <> 3 THEN
       RAISE EXCEPTION 'Revision/audit mismatch';
    END IF;
END $$;

-- Partially populated reexport must not delete existing absent metrics.
DO $$
DECLARE r jsonb;
BEGIN
    SELECT vitalink_c_test.ingest(
        '2026-12-28', repeat('d',64), repeat('3',64),
        jsonb_build_array(vitalink_c_test.metric('zepp_daily_steps',122))
    ) INTO r;
    IF r->>'noop' <> '1' OR (SELECT count(*) FROM vitalink_c_test.metric_values) <> 2 THEN
        RAISE EXCEPTION 'Absent metric should remain unchanged: %', r;
    END IF;
END $$;

-- Failure mid-batch rolls back both candidate change and source_revision.
-- PL/pgSQL EXCEPTION creates a subtransaction for the expected failure.
DO $$
DECLARE got_error boolean := false;
BEGIN
    BEGIN
        PERFORM vitalink_c_test.ingest(
            '2026-12-28', repeat('e',64), repeat('4',64),
            jsonb_build_array(
                vitalink_c_test.metric('zepp_daily_steps',999),
                vitalink_c_test.metric('zepp_sleep_asleep_minutes',-1)
            )
        );
    EXCEPTION WHEN OTHERS THEN got_error := true;
    END;
    IF NOT got_error THEN RAISE EXCEPTION 'Negative metric must fail'; END IF;
    IF (SELECT value_numeric FROM vitalink_c_test.metric_values WHERE metric_name='zepp_daily_steps') <> 122
       OR EXISTS(SELECT 1 FROM vitalink_c_test.source_revisions WHERE raw_sha256=repeat('e',64)) THEN
        RAISE EXCEPTION 'Partial write detected after failed batch';
    END IF;
END $$;

-- Duplicated metric key within one file must fail atomically.
DO $$
DECLARE got_error boolean := false;
BEGIN
    BEGIN
        PERFORM vitalink_c_test.ingest(
            '2026-12-28', repeat('f',64), repeat('5',64),
            jsonb_build_array(
                vitalink_c_test.metric('zepp_daily_steps',999),
                vitalink_c_test.metric('zepp_daily_steps',998)
            )
        );
    EXCEPTION WHEN OTHERS THEN got_error := true;
    END;
    IF NOT got_error THEN RAISE EXCEPTION 'Duplicate metric must fail'; END IF;
    IF EXISTS(SELECT 1 FROM vitalink_c_test.source_revisions WHERE raw_sha256=repeat('f',64))
       OR (SELECT count(*) FROM vitalink_c_test.metric_values) <> 2 THEN
       RAISE EXCEPTION 'Duplicate failure left partial writes';
    END IF;
END $$;

-- Same raw checksum with different semantic hash/date is forbidden.
DO $$
DECLARE got_error boolean := false;
BEGIN
    BEGIN
        PERFORM vitalink_c_test.ingest('2026-12-28',repeat('a',64),repeat('f',64),'[]'::jsonb);
    EXCEPTION WHEN OTHERS THEN got_error := true;
    END;
    IF NOT got_error THEN RAISE EXCEPTION 'Archive checksum conflict must fail'; END IF;
END $$;

-- Reference checks after sequential tests.
DO $$
BEGIN
    IF (SELECT count(*) FROM vitalink_c_test.metric_values) <> 2
       OR (SELECT count(*) FROM vitalink_c_test.metric_events) <> 3
       OR (SELECT count(*) FROM vitalink_c_test.source_revisions) <> 4 THEN
       RAISE EXCEPTION 'Unexpected final ledger counts';
    END IF;
END $$;
