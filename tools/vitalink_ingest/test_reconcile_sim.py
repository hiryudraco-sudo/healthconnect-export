"""Synthetic tests for transaction and idempotence; NEVER touches Supabase."""
import copy
import importlib.util
import sqlite3
import tempfile
import threading
import unittest
from pathlib import Path

HERE = Path(__file__).parent
import sys
sys.path.insert(0, str(HERE))
import reconcile_sim


def plan(steps=123, sleep=433, *, hash_value="a"):
    return {
        "status": "DRY_RUN_ONLY",
        "semantic_sha256": hash_value,
        "metric_plan": [
            {
                "logical_key": "vitalink:zepp:2026-12-28:zepp_daily_steps:v1",
                "metric_name": "zepp_daily_steps", "value_numeric": steps, "unit": "steps"
            },
            {
                "logical_key": "vitalink:zepp:2026-12-28:zepp_sleep_asleep_minutes:v1",
                "metric_name": "zepp_sleep_asleep_minutes", "value_numeric": sleep, "unit": "min"
            },
        ],
    }


class LedgerSimTests(unittest.TestCase):
    def setUp(self):
        self.conn = sqlite3.connect(":memory:")
        reconcile_sim.create_synthetic_database(self.conn)

    def tearDown(self):
        self.conn.close()

    def test_initial_insert_then_duplicate_noop(self):
        first = reconcile_sim.apply_synthetic_plan(self.conn, plan())
        second = reconcile_sim.apply_synthetic_plan(self.conn, plan(hash_value="a"))
        self.assertEqual(first, {"INSERT": 2, "REVISE": 0, "NOOP": 0})
        self.assertEqual(second, {"INSERT": 0, "REVISE": 0, "NOOP": 2})
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM simulated_metrics").fetchone()[0], 2)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM simulated_events").fetchone()[0], 2)

    def test_new_source_hash_but_unchanged_values_is_noop(self):
        reconcile_sim.apply_synthetic_plan(self.conn, plan(hash_value="a"))
        self.assertEqual(
            reconcile_sim.apply_synthetic_plan(self.conn, plan(hash_value="b")),
            {"INSERT": 0, "REVISE": 0, "NOOP": 2},
        )

    def test_revision_updates_only_changed_metric(self):
        reconcile_sim.apply_synthetic_plan(self.conn, plan())
        revised = reconcile_sim.apply_synthetic_plan(self.conn, plan(steps=124, hash_value="b"))
        self.assertEqual(revised, {"INSERT": 0, "REVISE": 1, "NOOP": 1})
        values = self.conn.execute(
            "SELECT logical_key,revision FROM simulated_metrics ORDER BY logical_key"
        ).fetchall()
        self.assertEqual(dict(values)["vitalink:zepp:2026-12-28:zepp_daily_steps:v1"], 2)

    def test_absence_does_not_remove_existing_metric(self):
        reconcile_sim.apply_synthetic_plan(self.conn, plan())
        partial = plan(hash_value="b")
        partial["metric_plan"] = partial["metric_plan"][:1]
        reconcile_sim.apply_synthetic_plan(self.conn, partial)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM simulated_metrics").fetchone()[0], 2)

    def test_rollback_of_incomplete_batch(self):
        broken = plan()
        broken["metric_plan"].append({
            "logical_key": "vitalink:zepp:2026-12-28:invalid:v1",
            "metric_name": "invalid", "value_numeric": float("nan"), "unit": "count"
        })
        with self.assertRaises(ValueError):
            reconcile_sim.apply_synthetic_plan(self.conn, broken)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM simulated_metrics").fetchone()[0], 0)

    def test_two_competing_writers_one_canonical_value(self):
        # A local temporary SQLite file only, with distinct connections and threads.
        with tempfile.TemporaryDirectory() as tmp:
            db = str(Path(tmp) / "synthetic-only.db")
            with sqlite3.connect(db) as setup:
                reconcile_sim.create_synthetic_database(setup)
            barrier = threading.Barrier(2)
            result = []
            errors = []

            def worker():
                try:
                    c = sqlite3.connect(db, timeout=5.0)
                    barrier.wait(timeout=5.0)
                    result.append(reconcile_sim.apply_synthetic_plan(c, plan()))
                    c.close()
                except Exception as e:
                    errors.append(e)

            threads = [threading.Thread(target=worker), threading.Thread(target=worker)]
            for t in threads:
                t.start()
            for t in threads:
                t.join(timeout=8.0)
            self.assertFalse(errors)
            self.assertEqual(len(result), 2)
            with sqlite3.connect(db) as verify:
                self.assertEqual(verify.execute("SELECT COUNT(*) FROM simulated_metrics").fetchone()[0], 2)
                self.assertEqual(verify.execute("SELECT COUNT(*) FROM simulated_events").fetchone()[0], 2)
            self.assertEqual(sum(r["INSERT"] for r in result), 2)
            self.assertEqual(sum(r["NOOP"] for r in result), 2)


if __name__ == "__main__":
    unittest.main()
