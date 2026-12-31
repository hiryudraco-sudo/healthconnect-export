"""Synthetic archive checks: no personal health data, no network."""
import hashlib
import tempfile
import unittest
from pathlib import Path

from archive_sim import archive_synthetic_bytes, verify_synthetic_archive, ArchiveIntegrityError


class ArchiveSimTests(unittest.TestCase):
    def test_same_object_never_overwritten(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            original = b'{"date":"2090-01-02","test":1}'
            digest, created = archive_synthetic_bytes(root, original)
            self.assertTrue(created)
            digest2, created2 = archive_synthetic_bytes(root, original)
            self.assertEqual(digest, digest2)
            self.assertFalse(created2)
            self.assertTrue(verify_synthetic_archive(root, digest))

    def test_new_revision_preserves_old(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            prior = b'{"date":"2090-01-02","test":1}'
            later = b'{"date":"2090-01-02","test":2}'
            d1, _ = archive_synthetic_bytes(root, prior)
            d2, _ = archive_synthetic_bytes(root, later)
            self.assertNotEqual(d1, d2)
            self.assertTrue(verify_synthetic_archive(root, d1))
            self.assertTrue(verify_synthetic_archive(root, d2))
            self.assertEqual(
                (root / "sha256" / d1[:2] / d1).read_bytes(), prior
            )

    def test_tampering_is_detected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            data = b"synthetic-test"
            digest, _ = archive_synthetic_bytes(root, data)
            path = root / "sha256" / digest[:2] / digest
            path.chmod(0o600)
            path.write_bytes(b"modified")
            self.assertFalse(verify_synthetic_archive(root, digest))
            with self.assertRaises(ArchiveIntegrityError):
                archive_synthetic_bytes(root, data)


if __name__ == "__main__":
    unittest.main()
