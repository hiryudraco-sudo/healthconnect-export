"""Tests for sanitized audit of existing European GCS briefing buckets."""
import unittest
from audit_existing_gcs import audit, normalize_metadata


class ReadOnlyGcsAuditTests(unittest.TestCase):
    def setUp(self):
        self.bucket = {
            "location": "europe-west1",
            "storageClass": "STANDARD",
            "iamConfiguration": {
                "uniformBucketLevelAccess": {"enabled": True},
                "publicAccessPrevention": "enforced"
            },
            "softDeletePolicy": {"retentionDurationSeconds": 604800},
            "retentionPolicy": {},
            "versioning": {"enabled": False},
            "lifecycle": {
                "rule": [
                    {"action": {"type": "Delete"},
                     "condition": {"age": 5, "matchesPrefix": ["briefing/"]}}
                ]
            }
        }
        self.iam = {"bindings": [
            {"role": "roles/storage.objectViewer",
             "members": ["serviceAccount:some-private-identity@example.com"],
             "condition": {"expression": "resource.name.startsWith('briefing/')"}}
        ]}

    def test_sanitized_output_contains_no_principal_identity(self):
        r = audit("briefing-copilote-gmail-state-522755099589", self.bucket, self.iam)
        self.assertEqual(r["location"], "EUROPE-WEST1")
        self.assertTrue(r["candidate_eligible_for_review"])
        self.assertEqual(r["soft_delete_retention_seconds"], 604800)
        self.assertEqual(r["lifecycle_rules"][0]["prefixes"], ["briefing/"])
        self.assertEqual(r["iam_binding_summary_without_members"][0]["role"],
                         "roles/storage.objectViewer")
        self.assertNotIn("some-private-identity", str(r))
        self.assertTrue(any("Shared briefing" in x for x in r["warnings"]))

    def test_non_european_location_is_blocked(self):
        self.bucket["location"] = "us-central1"
        r = audit("briefing-copilote-yahoo-state-522755099589", self.bucket, self.iam)
        self.assertFalse(r["candidate_eligible_for_review"])

    def test_locked_long_retention_blocks_short_ttl(self):
        self.bucket["retentionPolicy"] = {"retentionPeriod": "7776000", "isLocked": True}
        r = audit("briefing-copilote-gmail-state-522755099589",
                  self.bucket, self.iam, ttl_days=14)
        self.assertFalse(r["candidate_eligible_for_review"])
        self.assertTrue(r["retention_locked"])

    def test_input_is_not_modified(self):
        from copy import deepcopy
        before = deepcopy(self.bucket)
        audit("briefing-copilote-gmail-state-522755099589", self.bucket, self.iam)
        self.assertEqual(before, self.bucket)

    def test_denied_iam_retains_metadata_and_marks_blocker(self):
        import io
        import subprocess
        from contextlib import redirect_stdout
        from unittest.mock import patch
        from audit_existing_gcs import main
        import json
        with patch("sys.argv", [
            "audit_existing_gcs.py", "--bucket",
            "briefing-copilote-gmail-state-522755099589"
        ]), patch("audit_existing_gcs.read_gcloud_json", side_effect=[
            self.bucket, subprocess.CalledProcessError(1, ["gcloud"])
        ]), redirect_stdout(io.StringIO()) as stdout:
            self.assertEqual(main(), 2)
        report = json.loads(stdout.getvalue())["buckets"][0]
        self.assertEqual(report["location"], "EUROPE-WEST1")
        self.assertFalse(report["candidate_eligible_for_review"])
        self.assertEqual(report["iam_status"], "UNVERIFIED_INSUFFICIENT_READ_PERMISSION")
        self.assertTrue(report["read_only"])

    def test_public_access_prevention_needs_review(self):
        self.bucket["iamConfiguration"]["publicAccessPrevention"] = "unspecified"
        r = audit("briefing-copilote-gmail-state-522755099589", self.bucket, self.iam)
        self.assertTrue(any("Public access" in x for x in r["warnings"]))


if __name__ == "__main__":
    unittest.main()
