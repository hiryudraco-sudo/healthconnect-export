"""Synthetic in-memory SQLite ledger for phase B/C race and revision qualification.

This module NEVER connects to Supabase, Drive, GCP or any production database.
It models a candidate unique logical-key strategy and raw/semantic revisions.
Do not use as a production writer without schema approval and a security review.
"""
from __future__ import annotations

import json
import sqlite3

SCHEMA = """
CREATE TABLE simulated_metrics (
    logical_key TEXT PRIMARY KEY,
    value_json TEXT NOT NULL,
    value_sha256 TEXT NOT NULL,
    revision INTEGER NOT NULL,
    last_source_semantic_sha256 TEXT NOT NULL
);
CREATE TABLE simulated_events (
    event_id INTEGER PRIMARY KEY AUTOINCREMENT,
    logical_key TEXT NOT NULL,
    action TEXT NOT NULL,
    old_value_json TEXT,
    new_value_json TEXT NOT NULL,
    source_semantic_sha256 TEXT NOT NULL
);
"""


def create_synthetic_database(conn: sqlite3.Connection) -> None:
    """Only call on an isolated local SQLite connection during tests."""
    conn.executescript(SCHEMA)


def candidate_value(metric: dict) -> str:
    """Do not hash volatile metadata, provenance timestamps or export time."""
    import hashlib

    data = {"value_numeric": metric["value_numeric"], "unit": metric["unit"]}
    value = json.dumps(data, sort_keys=True, separators=(",", ":"), allow_nan=False)
    return value, hashlib.sha256(value.encode()).hexdigest()


def apply_synthetic_plan(conn: sqlite3.Connection, report: dict) -> dict:
    """Atomically process a C1 dry-run result; caller owns a local test DB.

    BEGIN IMMEDIATE serializes two writers so they cannot both observe absence.
    A semantic content revision that changes no mapped metrics is a metric NOOP.
    Transaction rollback protects against a partially written daily batch.
    """
    assert report["status"] == "DRY_RUN_ONLY"
    conn.execute("BEGIN IMMEDIATE")
    counts = {"INSERT": 0, "REVISE": 0, "NOOP": 0}
    try:
        for metric in report["metric_plan"]:
            key = metric["logical_key"]
            value_json, value_sha = candidate_value(metric)
            existing = conn.execute(
                "SELECT value_json,value_sha256,revision FROM simulated_metrics WHERE logical_key = ?",
                (key,),
            ).fetchone()
            if existing is None:
                conn.execute(
                    "INSERT INTO simulated_metrics VALUES(?,?,?,?,?)",
                    (key, value_json, value_sha, 1, report["semantic_sha256"]),
                )
                action, old = "INSERT", None
            elif existing[1] == value_sha:
                action, old = "NOOP", existing[0]
            else:
                conn.execute(
                    """UPDATE simulated_metrics
                    SET value_json = ?, value_sha256 = ?, revision = ?,
                        last_source_semantic_sha256 = ?
                    WHERE logical_key = ?""",
                    (value_json, value_sha, existing[2] + 1, report["semantic_sha256"], key),
                )
                action, old = "REVISE", existing[0]
            counts[action] += 1
            if action != "NOOP":
                conn.execute(
                    """INSERT INTO simulated_events
                    (logical_key,action,old_value_json,new_value_json,source_semantic_sha256)
                    VALUES(?,?,?,?,?)""",
                    (key, action, old, value_json, report["semantic_sha256"]),
                )
        conn.commit()
        return counts
    except Exception:
        conn.rollback()
        raise
