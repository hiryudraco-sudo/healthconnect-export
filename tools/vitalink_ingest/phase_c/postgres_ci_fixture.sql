-- PHASE C TEST FIXTURE ONLY. DO NOT apply to Supabase.
-- The schema is created exclusively in an ephemeral GitHub Actions Postgres container.
-- This is NOT a production migration. No real patient/health data.
BEGIN;
CREATE SCHEMA vitalink_c_test;
REVOKE ALL ON SCHEMA vitalink_c_test FROM PUBLIC;

CREATE TABLE vitalink_c_test.metric_values (
    logical_key text PRIMARY KEY,
    measurement_date date NOT NULL,
    metric_name text NOT NULL CHECK (metric_name LIKE 'zepp_%'),
    value_numeric numeric NOT NULL,
    unit text NOT NULL,
    revision integer NOT NULL DEFAULT 1 CHECK (revision > 0),
    source_semantic_sha256 text NOT NULL,
    modified_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (measurement_date, metric_name)
);
CREATE TABLE vitalink_c_test.source_revisions (
    raw_sha256 text PRIMARY KEY,
    semantic_sha256 text NOT NULL,
    measurement_date date NOT NULL,
    seen_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE vitalink_c_test.metric_events (
    event_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    logical_key text NOT NULL,
    action text NOT NULL CHECK (action IN ('INSERT', 'REVISE')),
    old_value numeric,
    new_value numeric NOT NULL,
    old_unit text,
    new_unit text NOT NULL,
    semantic_sha256 text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

-- The single-statement RPC boundary is essential when the eventual caller
-- uses a stateless Supabase/Data API client; a multi-call transaction is unsafe.
CREATE FUNCTION vitalink_c_test.ingest(
    p_measurement_date date,
    p_raw_sha text,
    p_semantic_sha text,
    p_metrics jsonb
) RETURNS jsonb
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = pg_catalog
AS $$
DECLARE
    rec jsonb;
    key text;
    name text;
    unit_name text;
    value_n numeric;
    previous vitalink_c_test.metric_values%ROWTYPE;
    inserts integer := 0;
    revisions integer := 0;
    noops integer := 0;
BEGIN
    IF p_measurement_date IS NULL
       OR p_raw_sha IS NULL OR p_raw_sha !~ '^[a-f0-9]{64}$'
       OR p_semantic_sha IS NULL OR p_semantic_sha !~ '^[a-f0-9]{64}$'
       OR p_metrics IS NULL OR jsonb_typeof(p_metrics) <> 'array'
       OR jsonb_array_length(p_metrics) > 100 THEN
        RAISE EXCEPTION 'Invalid phase-C ingestion envelope';
    END IF;

    -- Serialize all writers for a single day; transaction-scoped lock is
    -- released automatically upon commit or exception rollback.
    PERFORM pg_catalog.pg_advisory_xact_lock(
        pg_catalog.hashtextextended('vitalink:zepp:' || p_measurement_date::text, 0)
    );

    -- Same raw file must never be associated with a different semantic hash/date.
    IF EXISTS(
        SELECT 1 FROM vitalink_c_test.source_revisions
        WHERE raw_sha256 = p_raw_sha
          AND (semantic_sha256 <> p_semantic_sha OR measurement_date <> p_measurement_date)
    ) THEN
        RAISE EXCEPTION 'Archive reference integrity conflict';
    END IF;

    INSERT INTO vitalink_c_test.source_revisions
        (raw_sha256, semantic_sha256, measurement_date)
    VALUES (p_raw_sha, p_semantic_sha, p_measurement_date)
    ON CONFLICT(raw_sha256) DO NOTHING;

    IF EXISTS(
        SELECT 1
        FROM jsonb_array_elements(p_metrics) AS e(item)
        GROUP BY item->>'metric_name'
        HAVING count(*) > 1
    ) THEN
        RAISE EXCEPTION 'Duplicate metric in one daily plan';
    END IF;

    FOR rec IN SELECT value FROM jsonb_array_elements(p_metrics)
    LOOP
        IF jsonb_typeof(rec) <> 'object'
           OR jsonb_typeof(rec->'value_numeric') <> 'number'
           OR jsonb_typeof(rec->'metric_name') <> 'string'
           OR jsonb_typeof(rec->'unit') <> 'string'
           OR jsonb_typeof(rec->'logical_key') <> 'string' THEN
            RAISE EXCEPTION 'Malformed metric in plan';
        END IF;
        name := rec->>'metric_name';
        unit_name := rec->>'unit';
        key := rec->>'logical_key';
        IF name !~ '^zepp_[a-z0-9_]+$'
           OR length(name) > 100
           OR length(unit_name) NOT BETWEEN 1 AND 24
           OR key <> 'vitalink:zepp:' || p_measurement_date::text || ':' || name || ':v1'
           OR (rec->>'measurement_date') IS DISTINCT FROM p_measurement_date::text
           OR (rec->>'source_package') IS DISTINCT FROM 'com.huami.watch.hmwatchmanager' THEN
            RAISE EXCEPTION 'Inconsistent metric identity/provenance';
        END IF;

        value_n := (rec->>'value_numeric')::numeric;
        IF value_n < 0 OR value_n > 100000000 THEN
            RAISE EXCEPTION 'Invalid metric numeric value';
        END IF;

        SELECT * INTO previous
        FROM vitalink_c_test.metric_values
        WHERE logical_key = key FOR UPDATE;
        IF NOT FOUND THEN
            INSERT INTO vitalink_c_test.metric_values
                (logical_key, measurement_date, metric_name, value_numeric, unit, source_semantic_sha256)
            VALUES (key, p_measurement_date, name, value_n, unit_name, p_semantic_sha);
            INSERT INTO vitalink_c_test.metric_events
                (logical_key,action,old_value,new_value,old_unit,new_unit,semantic_sha256)
            VALUES (key,'INSERT',NULL,value_n,NULL,unit_name,p_semantic_sha);
            inserts := inserts + 1;
        ELSIF previous.value_numeric IS DISTINCT FROM value_n
            OR previous.unit IS DISTINCT FROM unit_name THEN
            UPDATE vitalink_c_test.metric_values
            SET value_numeric=value_n, unit=unit_name, revision=revision+1,
                source_semantic_sha256=p_semantic_sha, modified_at=now()
            WHERE logical_key=key;
            INSERT INTO vitalink_c_test.metric_events
                (logical_key,action,old_value,new_value,old_unit,new_unit,semantic_sha256)
            VALUES (key,'REVISE',previous.value_numeric,value_n,previous.unit,unit_name,p_semantic_sha);
            revisions := revisions + 1;
        ELSE
            noops := noops + 1;
        END IF;
    END LOOP;
    RETURN jsonb_build_object('inserted', inserts, 'revised', revisions,
                              'noop', noops, 'processed', inserts+revisions+noops);
END;
$$;

REVOKE ALL ON FUNCTION vitalink_c_test.ingest(date,text,text,jsonb) FROM PUBLIC;
COMMIT;
