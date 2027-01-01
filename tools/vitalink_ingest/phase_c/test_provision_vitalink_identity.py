"""Synthetic IAM guard tests only. Never uses Google credentials or network."""
import unittest
from unittest.mock import patch
import provision_vitalink_identity as target


class DedicatedIdentityTests(unittest.TestCase):
    def setUp(self):
        self.project = {"projectId": target.PROJECT, "projectNumber": target.PROJECT_NUMBER}
        self.bucket = {
            "name": target.BUCKET, "location": "EUROPE-WEST1",
            "default_storage_class": "STANDARD",
            "public_access_prevention": "enforced",
            "uniform_bucket_level_access": True,
        }
        self.empty_iam = {"bindings": []}

    def test_default_plan_is_read_only(self):
        p = target.plan(self.project, self.bucket, self.empty_iam, False)
        self.assertTrue(p["create_service_account"])
        self.assertEqual(p["grant_roles"], sorted(target.ROLES))
        self.assertTrue(p["no_deletion_role"])

    def test_already_configured_is_noop(self):
        iam = {"bindings": [
            {"role": role, "members": [target.MEMBER]} for role in target.ROLES
        ]}
        p = target.plan(self.project, self.bucket, iam, True)
        self.assertEqual(p["status"], "ALREADY_CONFIGURED")
        self.assertEqual(p["grant_roles"], [])

    def test_unexpected_broad_access_blocks(self):
        iam = {"bindings": [{
            "role": "roles/storage.objectAdmin", "members": [target.MEMBER]
        }]}
        with self.assertRaises(ValueError):
            target.plan(self.project, self.bucket, iam, True)

    def test_existing_read_role_only_requires_creator(self):
        iam = {"bindings": [{
            "role": "roles/storage.objectViewer", "members": [target.MEMBER]
        }]}
        p = target.plan(self.project, self.bucket, iam, True)
        self.assertEqual(p["grant_roles"], ["roles/storage.objectCreator"])

    def test_wrong_bucket_rejected(self):
        b = dict(self.bucket)
        b["name"] = "briefing-copilote-gmail-state-522755099589"
        with self.assertRaises(ValueError):
            target.plan(self.project, b, self.empty_iam, False)

    def test_unexpected_project_rejected(self):
        with self.assertRaises(ValueError):
            target.plan({"projectId":"another","projectNumber":"123"},
                        self.bucket, self.empty_iam, False)

    def test_not_found_error_code_is_treated_as_absent(self):
        from types import SimpleNamespace
        failure = SimpleNamespace(returncode=1, stderr="NOT_FOUND: service account unavailable", stdout="")
        with patch.object(target.subprocess, "run", return_value=failure):
            self.assertFalse(target.inspect_account())

    def test_permission_denied_is_not_interpreted_as_missing(self):
        from types import SimpleNamespace
        failure = SimpleNamespace(returncode=1, stderr="PERMISSION_DENIED: iam.serviceAccounts.get", stdout="")
        with patch.object(target.subprocess, "run", return_value=failure):
            with self.assertRaises(RuntimeError):
                target.inspect_account()

    def test_default_does_not_mutate(self):
        fake = (target.plan(self.project, self.bucket, self.empty_iam, False), False)
        with patch.object(target, "snapshot", return_value=fake), patch.object(
            target.subprocess, "run"
        ) as run:
            p = target.provision()
        self.assertEqual(p["mutations"], 0)
        run.assert_not_called()

    def test_configured_identity_does_not_recreate(self):
        iam = {"bindings": [{"role": role,"members":[target.MEMBER]} for role in target.ROLES]}
        fake = (target.plan(self.project, self.bucket, iam, True), True)
        with patch.object(target, "snapshot", return_value=fake), patch.object(
            target.subprocess, "run"
        ) as run:
            p = target.provision(apply=True)
        self.assertEqual(p["mutations"], 0)
        run.assert_not_called()

    def test_apply_only_grants_bucket_scoped_roles(self):
        before = (target.plan(self.project, self.bucket, self.empty_iam, False), False)
        iam = {"bindings": [{"role": role, "members": [target.MEMBER]} for role in target.ROLES]}
        after = (target.plan(self.project, self.bucket, iam, True), True)
        with patch.object(target, "snapshot", side_effect=[before, after]), patch.object(
            target.subprocess, "run"
        ) as run:
            result = target.provision(apply=True)
        self.assertEqual(result["status"], "CONFIGURED_AND_VERIFIED")
        self.assertEqual(run.call_count, 3)
        cmds = [call.args[0] for call in run.call_args_list]
        self.assertEqual(cmds[0][:5], ["gcloud","iam","service-accounts","create","vitalink-ingest"])
        for cmd in cmds[1:]:
            self.assertIn(f"gs://{target.BUCKET}", cmd)
            self.assertNotIn("roles/storage.objectAdmin", cmd)
            self.assertNotIn("roles/storage.admin", cmd)
            self.assertNotIn("keys", cmd)


if __name__ == "__main__":
    unittest.main()
