"""Strictly synthetic bucket metadata; no Google Cloud access."""
import unittest
from gcs_preflight import evaluate_bucket


class GcsBucketPreflightTests(unittest.TestCase):
    def test_europe_standard_bucket_eligible_for_review(self):
        r=evaluate_bucket({
            "location":"EUROPE-WEST9", "storage_class":"STANDARD",
            "uniform_bucket_level_access": True,
            "retention_period_seconds": 0,
            "soft_delete_retention_seconds": 0,
            "versioning_enabled": False,
        })
        self.assertTrue(r["eligible_for_review"])
        self.assertTrue(r["read_only"])

    def test_us_bucket_fails_sovereignty(self):
        self.assertFalse(evaluate_bucket({
            "location":"US","storage_class":"STANDARD",
            "uniform_bucket_level_access":True
        })["eligible_for_review"])

    def test_locked_long_retention_blocks_purge(self):
        r=evaluate_bucket({
            "location":"EU","storage_class":"STANDARD",
            "uniform_bucket_level_access":True,
            "retention_period_seconds":60*86400
        },ttl_days=14)
        self.assertFalse(r["eligible_for_review"])

    def test_soft_delete_and_versioning_warning(self):
        r=evaluate_bucket({
            "location":"EU","storage_class":"STANDARD",
            "uniform_bucket_level_access":True,
            "soft_delete_retention_seconds":7*86400,
            "versioning_enabled":True
        })
        self.assertTrue(r["eligible_for_review"])
        self.assertTrue(any("Soft delete" in s for s in r["warnings"]))
        self.assertTrue(any("Versioning" in s for s in r["warnings"]))

    def test_ubla_required(self):
        self.assertFalse(evaluate_bucket({
            "location":"EU","storage_class":"STANDARD",
            "uniform_bucket_level_access":False
        })["eligible_for_review"])


if __name__=="__main__":
    unittest.main()
