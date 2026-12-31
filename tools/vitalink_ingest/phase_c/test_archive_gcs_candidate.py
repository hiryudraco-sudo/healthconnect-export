"""No cloud credentials: synthetic bucket tests for conditional storage writes."""
import hashlib
import unittest

from archive_gcs_candidate import ArchiveCorruption, store_verified


class PreconditionFailed(Exception):
    code = 412


class FakeBlob:
    def __init__(self, objects, name):
        self.objects, self.name = objects, name

    def upload_from_string(self, content, **kwargs):
        assert kwargs["if_generation_match"] == 0
        if self.name in self.objects:
            raise PreconditionFailed("already exists")
        self.objects[self.name] = content

    def download_as_bytes(self):
        return self.objects[self.name]


class FakeBucket:
    def __init__(self):
        self.objects = {}

    def blob(self, name):
        return FakeBlob(self.objects, name)


class RemoteArchiveTests(unittest.TestCase):
    def test_create_and_repeat_are_identical(self):
        bucket = FakeBucket()
        first = store_verified(bucket, b'{"date":"2090-01-02","fake":1}')
        second = store_verified(bucket, b'{"date":"2090-01-02","fake":1}')
        self.assertTrue(first["created"])
        self.assertFalse(second["created"])
        self.assertEqual(first["object_name"], second["object_name"])
        self.assertEqual(len(bucket.objects), 1)

    def test_revisions_kept_separately(self):
        bucket = FakeBucket()
        first = store_verified(bucket, b'{"fake":1}')
        second = store_verified(bucket, b'{"fake":2}')
        self.assertNotEqual(first["raw_sha256"], second["raw_sha256"])
        self.assertEqual(len(bucket.objects), 2)

    def test_checksum_detects_tampering(self):
        bucket = FakeBucket()
        first = store_verified(bucket, b"unchanged")
        bucket.objects[first["object_name"]] = b"corrupted"
        with self.assertRaises(ArchiveCorruption):
            store_verified(bucket, b"unchanged")


if __name__ == "__main__":
    unittest.main()
