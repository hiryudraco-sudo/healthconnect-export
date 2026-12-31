"""Synthetic tests only: no user health data or Supabase credentials."""
import copy
import importlib.util
import json
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("dry_run.py")
spec = importlib.util.spec_from_file_location("vitalink_dry_run", SCRIPT)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

SOURCE = module.SOURCE


def fixture():
    return {
        "date": "2026-12-28",
        "steps": {"total_steps": 121, "records_count": 4},
        "sleep": {
            "sleep_duration_minutes": 75,
            "total_duration_minutes": 80,
            "sleep_stages": {"Light sleep": 50, "Deep sleep": 15, "REM sleep": 10, "Awake": 5},
            "records_count": 1,
        },
        "heart_rate_variability_rmssd": {
            "avg_rmssd_ms": 28.5, "min_rmssd_ms": 20, "max_rmssd_ms": 40,
            "records_count": 2,
            "readings": [
                {"time": "2026-12-28T07:00+01:00", "rmssd_ms": 20, "source": SOURCE},
                {"time": "2026-12-28T07:01+01:00", "rmssd_ms": 37, "source": SOURCE},
            ],
        },
        "metadata": {
            "app_version": "1.14",
            "export_timestamp": "2026-12-29T22:10:27",
            "timezone": "Europe/Paris",
        },
        "provenance": {
            "selection_mode": "explicit", "selected_source": SOURCE,
            "sources_by_type": {
                "steps": [SOURCE], "sleep": [SOURCE], "heart_rate_variability_rmssd": [SOURCE]
            },
        },
    }


def pack(x, *, sort=False):
    return json.dumps(x, ensure_ascii=False, sort_keys=sort).encode()


class DryRunTests(unittest.TestCase):
    def test_metrics_and_no_write(self):
        plan = module.prepare(pack(fixture()))
        x = {m["metric_name"]: m["value_numeric"] for m in plan["metric_plan"]}
        self.assertEqual(x["zepp_sleep_asleep_minutes"], 75)
        self.assertEqual(x["zepp_sleep_session_minutes"], 80)
        self.assertEqual(x["zepp_sleep_awake_minutes"], 5)
        self.assertEqual(x["zepp_daily_steps"], 121)
        self.assertAlmostEqual(x["zepp_hrv_rmssd_mean_ms"], 28.5)
        self.assertEqual(plan["writes_performed"], 0)

    def test_semantic_hash_ignores_only_volatile_export_timestamp_and_json_order(self):
        a = fixture()
        b = copy.deepcopy(a)
        b["metadata"]["export_timestamp"] = "2026-12-30T05:02:46.644043"
        p, q = module.prepare(pack(a)), module.prepare(pack(b, sort=True))
        self.assertEqual(p["semantic_sha256"], q["semantic_sha256"])
        self.assertNotEqual(p["raw_sha256"], q["raw_sha256"])
        b["steps"]["total_steps"] = 122
        self.assertNotEqual(p["semantic_sha256"], module.prepare(pack(b))["semantic_sha256"])

    def test_zero_is_valid_but_missing_is_not_rewritten(self):
        a = fixture()
        a["steps"]["total_steps"] = 0
        self.assertIn("zepp_daily_steps", [x["metric_name"] for x in module.prepare(pack(a))["metric_plan"]])
        del a["steps"]
        del a["provenance"]["sources_by_type"]["steps"]
        self.assertNotIn("zepp_daily_steps", [x["metric_name"] for x in module.prepare(pack(a))["metric_plan"]])

    def test_fit_provenance_rejected(self):
        a = fixture()
        a["provenance"]["sources_by_type"]["sleep"] = ["com.google.android.apps.fitness"]
        with self.assertRaises(module.InvalidExport):
            module.prepare(pack(a))

    def test_fit_reading_rejected(self):
        a = fixture()
        a["heart_rate_variability_rmssd"]["readings"][0]["source"] = "com.google.android.apps.fitness"
        with self.assertRaises(module.InvalidExport):
            module.prepare(pack(a))

    def test_sleep_mismatch_rejected(self):
        a = fixture()
        a["sleep"]["sleep_duration_minutes"] = 80
        with self.assertRaises(module.InvalidExport):
            module.prepare(pack(a))

    def test_legacy_version_and_unknown_timezone_quarantined(self):
        for key, bad in [("app_version", "1.13"), ("timezone", "UTC")]:
            a = fixture()
            a["metadata"][key] = bad
            with self.assertRaises(module.InvalidExport):
                module.prepare(pack(a))

    def test_p1_excludes_optional_p2(self):
        a = fixture()
        a["heart_rate"] = {"avg_bpm": 65, "records_count": 123}
        a["provenance"]["sources_by_type"]["heart_rate"] = [SOURCE]
        plan = module.prepare(pack(a), level="P1")
        self.assertNotIn("zepp_daily_hr_mean_bpm", [m["metric_name"] for m in plan["metric_plan"]])

    def test_boolean_and_negative_not_accepted(self):
        for value in (True, -3, float("nan")):
            a = fixture()
            a["steps"]["total_steps"] = value
            with self.assertRaises(module.InvalidExport):
                module.prepare(pack(a))

    def test_timestamp_only_not_business_revision(self):
        a = fixture()
        b = copy.deepcopy(a)
        b["metadata"]["export_timestamp"] = "2026-12-30T05:03:00"
        self.assertEqual(module.prepare(pack(a))["semantic_sha256"], module.prepare(pack(b))["semantic_sha256"])


if __name__ == "__main__":
    unittest.main()
