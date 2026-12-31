-- Run only against vitalink_phase_c_test after postgres_existing_schema_fixture.sql.
\set ON_ERROR_STOP on
SET ROLE vitalink_ci_writer;
DO $$
DECLARE r jsonb;
BEGIN
 SELECT vitalink_ingest.ingest(
 '2026-12-28',repeat('a',64),repeat('1',64),
 'vitalink/sha256/aa/'||repeat('a',64),
 jsonb_build_array(
  jsonb_build_object(
   'metric_name','zepp_daily_steps','value_numeric',12171,'unit','steps',
   'logical_key','vitalink:zepp:2026-12-28:zepp_daily_steps:v1',
   'measurement_date','2026-12-28','source_package','com.huami.watch.hmwatchmanager'),
  jsonb_build_object(
   'metric_name','zepp_sleep_asleep_minutes','value_numeric',433,'unit','min',
   'logical_key','vitalink:zepp:2026-12-28:zepp_sleep_asleep_minutes:v1',
   'measurement_date','2026-12-28','source_package','com.huami.watch.hmwatchmanager')
 )) INTO r;
 IF r->>'inserted'<>'2' THEN RAISE EXCEPTION 'insert failed %',r; END IF;
END $$;

DO $$
DECLARE r jsonb;
BEGIN
 SELECT vitalink_ingest.ingest(
 '2026-12-28',repeat('b',64),repeat('1',64),
 'vitalink/sha256/bb/'||repeat('b',64),
 jsonb_build_array(
  jsonb_build_object(
   'metric_name','zepp_daily_steps','value_numeric',12171,'unit','steps',
   'logical_key','vitalink:zepp:2026-12-28:zepp_daily_steps:v1',
   'measurement_date','2026-12-28','source_package','com.huami.watch.hmwatchmanager'),
  jsonb_build_object(
   'metric_name','zepp_sleep_asleep_minutes','value_numeric',433,'unit','min',
   'logical_key','vitalink:zepp:2026-12-28:zepp_sleep_asleep_minutes:v1',
   'measurement_date','2026-12-28','source_package','com.huami.watch.hmwatchmanager')
 )) INTO r;
 IF r->>'noop'<>'2' THEN RAISE EXCEPTION 'no-op failed %',r; END IF;
END $$;

DO $$
DECLARE r jsonb;
BEGIN
 SELECT vitalink_ingest.ingest(
 '2026-12-28',repeat('c',64),repeat('2',64),
 'vitalink/sha256/cc/'||repeat('c',64),
 jsonb_build_array(
  jsonb_build_object(
   'metric_name','zepp_daily_steps','value_numeric',12172,'unit','steps',
   'logical_key','vitalink:zepp:2026-12-28:zepp_daily_steps:v1',
   'measurement_date','2026-12-28','source_package','com.huami.watch.hmwatchmanager')
 )) INTO r;
 IF r->>'revised'<>'1' THEN RAISE EXCEPTION 'revise failed %',r; END IF;
 IF (SELECT count(*) FROM public.metrics WHERE metric_name='daily_steps') <> 0 THEN
   RAISE EXCEPTION 'Machine can see declarative metrics despite RLS';
 END IF;
END $$;
RESET ROLE;

DO $$
BEGIN
 IF (SELECT count(*) FROM public.metrics)<>4 THEN
    RAISE EXCEPTION 'Declarative rows not preserved or duplicate device rows';
 END IF;
 IF (SELECT value_numeric FROM public.metrics WHERE metric_name='daily_steps')<>12200 OR
    (SELECT value_numeric FROM public.metrics WHERE metric_name='time_in_bed')<>485 THEN
    RAISE EXCEPTION 'Declarative metric changed';
 END IF;
 IF (SELECT revision FROM vitalink_ingest.metric_ledger
   WHERE logical_key='vitalink:zepp:2026-12-28:zepp_daily_steps:v1')<>2 THEN
    RAISE EXCEPTION 'Unexpected revision count';
 END IF;
 IF (SELECT count(*) FROM vitalink_ingest.metric_audit)<>3 THEN
    RAISE EXCEPTION 'Unexpected audit count';
 END IF;
 IF (SELECT measured_at FROM public.metrics WHERE metric_name='zepp_daily_steps')
    <> '2026-12-28T11:00:00Z'::timestamptz THEN
    RAISE EXCEPTION 'Europe/Paris noon to UTC wrong';
 END IF;
END $$;

SET ROLE vitalink_ci_writer;
-- A failure after a first valid metric cannot leave any revision or change.
DO $$
DECLARE failed bool:=false;
BEGIN
 BEGIN
   PERFORM vitalink_ingest.ingest(
     '2026-12-28',repeat('d',64),repeat('3',64),
     'vitalink/sha256/dd/'||repeat('d',64),
     jsonb_build_array(
       jsonb_build_object(
          'metric_name','zepp_daily_steps','value_numeric',9999,'unit','steps',
          'logical_key','vitalink:zepp:2026-12-28:zepp_daily_steps:v1',
          'measurement_date','2026-12-28','source_package','com.huami.watch.hmwatchmanager'),
       jsonb_build_object(
          'metric_name','daily_steps','value_numeric',8888,'unit','steps',
          'logical_key','vitalink:zepp:2026-12-28:daily_steps:v1',
          'measurement_date','2026-12-28','source_package','com.huami.watch.hmwatchmanager')
     ));
 EXCEPTION WHEN OTHERS THEN failed:=true;
 END;
 IF NOT failed THEN RAISE EXCEPTION 'Invalid name accepted'; END IF;
 IF (SELECT value_numeric FROM public.metrics WHERE metric_name='zepp_daily_steps')<>12172
 OR EXISTS(SELECT 1 FROM vitalink_ingest.archive_ledger WHERE raw_sha256=repeat('d',64)) THEN
     RAISE EXCEPTION 'Partial transaction survived';
 END IF;
END $$;
-- Machine may not modify declared data even by direct SQL.
DO $$
DECLARE n integer;
BEGIN
 UPDATE public.metrics SET value_numeric=0 WHERE metric_name='daily_steps';
 GET DIAGNOSTICS n=ROW_COUNT;
 IF n<>0 THEN RAISE EXCEPTION 'RLS leak on declarative metric'; END IF;
END $$;
RESET ROLE;

DO $$
BEGIN
 IF (SELECT count(*) FROM vitalink_ingest.archive_ledger)<>3
 OR (SELECT count(*) FROM vitalink_ingest.metric_audit)<>3 THEN
 RAISE EXCEPTION 'Unexpected archive or audit events after failed transaction'; END IF;
END $$;
