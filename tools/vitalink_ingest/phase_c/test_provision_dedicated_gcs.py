"""Provision script tests; all GCP subprocesses mocked. No cloud access."""
import unittest
from unittest.mock import patch
from types import SimpleNamespace
import provision_dedicated_gcs as m


class GcsProvisionTests(unittest.TestCase):
    def setUp(self):
        self.project = {"projectId": m.PROJECT, "projectNumber": m.PROJECT_NUMBER}
        self.bucket = {
            "location": "europe-west1",
            "storageClass": "STANDARD",
            "iamConfiguration": {
                "uniformBucketLevelAccess": {"enabled": True},
                "publicAccessPrevention": "enforced"
            },
        }

    def test_existing_bucket_verified_without_mutation(self):
        result = SimpleNamespace(returncode=0, stdout="{}", stderr="")
        with patch.object(m, "gcloud_json", side_effect=[self.project]), patch.object(
            m.subprocess, "run", return_value=result
        ) as run:
            # One mock handles lookup, no create: returned bucket body is synthetic.
            result.stdout = __import__("json").dumps(self.bucket)
            status = m.provision(apply=True)
        self.assertEqual(status["status"], "EXISTS_ALREADY_VERIFIED")
        self.assertEqual(status["mutations"], 0)
        self.assertEqual(run.call_count, 1)

    def test_dry_run_never_creates_bucket(self):
        missing = SimpleNamespace(returncode=1, stdout="", stderr="404 Not Found")
        with patch.object(m, "gcloud_json", return_value=self.project), patch.object(
            m.subprocess, "run", return_value=missing
        ) as run:
            result = m.provision(apply=False)
        self.assertEqual(result["status"], "READY_FOR_EXPLICIT_CREATION")
        self.assertEqual(result["mutations"], 0)
        self.assertEqual(run.call_count, 1)

    def test_apply_creates_and_verifies_only_after_404(self):
        missing = SimpleNamespace(returncode=1, stdout="", stderr="404 Not Found")
        with patch.object(m, "gcloud_json", side_effect=[self.project, self.bucket]), patch.object(
            m.subprocess, "run", side_effect=[missing, SimpleNamespace(returncode=0)]
        ) as run:
            result = m.provision(apply=True)
        self.assertEqual(result["status"], "CREATED_AND_VERIFIED")
        self.assertEqual(run.call_args_list[1].args[0], m.planned_command())
        self.assertNotIn("--soft-delete-duration", " ".join(m.planned_command()))

    def test_denied_metadata_lookup_does_not_create(self):
        denied = SimpleNamespace(returncode=1, stdout="", stderr="403 Forbidden")
        with patch.object(m, "gcloud_json", return_value=self.project), patch.object(
            m.subprocess, "run", return_value=denied
        ) as run:
            with self.assertRaises(RuntimeError):
                m.provision(apply=True)
        self.assertEqual(run.call_count, 1)

    def test_wrong_project_blocks_before_bucket_lookup(self):
        with patch.object(m, "gcloud_json", return_value={
            "projectId": "wrong", "projectNumber": "123"
        }), patch.object(m.subprocess, "run") as run:
            with self.assertRaises(ValueError):
                m.provision(apply=True)
        run.assert_not_called()

    def test_existing_wrong_region_blocks_without_mutation(self):
        data = dict(self.bucket)
        data["location"] = "us-central1"
        result = SimpleNamespace(returncode=0, stdout=__import__("json").dumps(data), stderr="")
        with patch.object(m, "gcloud_json", return_value=self.project), patch.object(
            m.subprocess, "run", return_value=result
        ) as run:
            with self.assertRaises(ValueError):
                m.provision(apply=True)
        self.assertEqual(run.call_count, 1)

    def test_public_access_prevention_case_is_normalized(self):
        data = __import__("copy").deepcopy(self.bucket)
        data["iamConfiguration"]["publicAccessPrevention"] = "ENFORCED"
        m.check_existing(data)

    def test_verification_error_explains_field_without_identity_data(self):
        data = __import__("copy").deepcopy(self.bucket)
        data["iamConfiguration"]["publicAccessPrevention"] = "inherited"
        with self.assertRaisesRegex(ValueError, "Public access prevention is not enforced"):
            m.check_existing(data)

    def test_gcloud_snake_case_metadata(self):
        actual = {
            "location": "EUROPE-WEST1",
            "storage_class": "STANDARD",
            "iam_config": {
                "uniform_bucket_level_access": {"enabled": True},
                "public_access_prevention": "enforced"
            },
            "soft_delete_policy": {"retention_duration_seconds": "604800"}
        }
        m.check_existing(actual)
        self.assertEqual(m.safe_bucket_summary(actual)["soft_delete_retention_seconds"], "604800")

    def test_exact_bucket_created_in_cloud_shell_2027_01_01(self):
        actual = {
            "creation_time": "2027-01-01T13:50:50+0000",
            "default_storage_class": "STANDARD",
            "location": "EUROPE-WEST1",
            "location_type": "region",
            "name": m.BUCKET,
            "public_access_prevention": "enforced",
            "soft_delete_policy": {"retentionDurationSeconds": "604800"},
            "uniform_bucket_level_access": True,
        }
        m.check_existing(actual)
        self.assertEqual(m.safe_bucket_summary(actual)["soft_delete_retention_seconds"], "604800")
        self.assertEqual(m.safe_bucket_summary(actual)["storage_class"], "STANDARD")

    def test_command_enforces_private_regional_storage(self):
        command = m.planned_command()
        for flag in (
            "--location=europe-west1",
            "--default-storage-class=STANDARD",
            "--uniform-bucket-level-access",
            "--public-access-prevention",
        ):
            self.assertIn(flag, command)
        self.assertNotIn("--no-public-access-prevention", command)


if __name__ == "__main__":
    unittest.main()
