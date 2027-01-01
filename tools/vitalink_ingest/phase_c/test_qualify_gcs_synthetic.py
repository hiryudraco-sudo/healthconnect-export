"""Synthetic tests for actual service-account GCS functional test operator tool."""
import hashlib
import unittest
from unittest.mock import patch
from types import SimpleNamespace
import qualify_gcs_synthetic as q


class FunctionalQualificationTests(unittest.TestCase):
    def test_synthetic_content_only(self):
        self.assertIn(b'"synthetic":true', q.DATA)
        self.assertEqual(hashlib.sha256(q.DATA).hexdigest(), q.DIGEST)
        self.assertTrue(q.OBJECT.startswith("vitalink/qualification/sha256/"))

    def test_preflight_valid_rights_no_write(self):
        def permissions(_, bucket):
            return {"storage.objects.create", "storage.objects.get", "storage.objects.list"} if bucket == q.BUCKET else set()
        with patch.object(q, "test_permissions", side_effect=permissions):
            result=q.verify_permissions("synthetic-token")
        self.assertFalse(result["delete_permission"])
        self.assertEqual(result["briefing"][q.BRIEFING[0]], "NO_PERMISSIONS")

    def test_overprivileged_target_rejected(self):
        def permissions(_, bucket):
            return {"storage.objects.create", "storage.objects.get", "storage.objects.delete"} if bucket == q.BUCKET else set()
        with patch.object(q, "test_permissions", side_effect=permissions):
            with self.assertRaises(q.QualificationBlocked):
                q.verify_permissions("synthetic-token")

    def test_other_bucket_access_rejected(self):
        def permissions(_, bucket):
            return {"storage.objects.create", "storage.objects.get"} if bucket in (q.BUCKET,q.BRIEFING[0]) else set()
        with patch.object(q, "test_permissions", side_effect=permissions):
            with self.assertRaises(q.QualificationBlocked):
                q.verify_permissions("synthetic-token")

    def test_impersonation_denial_blocks_without_fallback(self):
        with patch.object(q, "run", return_value=SimpleNamespace(returncode=1,stdout=b"",stderr=b"403")):
            with self.assertRaises(q.QualificationBlocked):
                q.token()

    def test_upload_create_only(self):
        with patch.object(q, "run", return_value=SimpleNamespace(returncode=0,stdout=b"",stderr=b"")) as run:
            self.assertEqual(q.upload_synthetic(), "CREATED")
            cmd=run.call_args.args[0]
            self.assertIn("--if-generation-match=0",cmd)
            self.assertIn("--content-type=application/json",cmd)
            self.assertEqual(run.call_args.kwargs["data"], q.DATA)

    def test_valid_readback(self):
        with patch.object(q, "run", return_value=SimpleNamespace(returncode=0,stdout=q.DATA,stderr=b"")):
            q.verify_readback()

    def test_bad_readback(self):
        with patch.object(q, "run", return_value=SimpleNamespace(returncode=0,stdout=b"bad",stderr=b"")):
            with self.assertRaises(q.QualificationBlocked):
                q.verify_readback()

    def test_overwrite_refused_only_on_precondition(self):
        with patch.object(q, "run", return_value=SimpleNamespace(returncode=1,stdout=b"",stderr=b"412 Precondition Failed")):
            q.verify_no_overwrite()
        with patch.object(q, "run", return_value=SimpleNamespace(returncode=1,stdout=b"",stderr=b"403 Forbidden")):
            with self.assertRaises(q.QualificationBlocked):
                q.verify_no_overwrite()

    def test_actual_overwrite_would_fail(self):
        with patch.object(q, "run", return_value=SimpleNamespace(returncode=0,stdout=b"",stderr=b"")):
            with self.assertRaises(q.QualificationBlocked):
                q.verify_no_overwrite()


if __name__=="__main__":
    unittest.main()
