"""All synthetic, no health data or cloud access."""
import unittest
from archive_decision import classify_revision


class ArchiveDecisionTests(unittest.TestCase):
    def setUp(self):
        self.a = "a" * 64
        self.b = "b" * 64

    def test_first_export_archived(self):
        self.assertEqual(classify_revision(None, self.a)["action"], "FIRST_OBSERVATION")
        self.assertTrue(classify_revision(None, self.a)["archive"])

    def test_timestamp_only_reexport_does_not_duplicate_raw_object(self):
        decision = classify_revision(self.a, self.a)
        self.assertEqual(decision["action"], "SEMANTIC_NOOP")
        self.assertFalse(decision["archive"])
        self.assertFalse(decision["db_write"])

    def test_changed_data_is_preserved(self):
        decision = classify_revision(self.a, self.b)
        self.assertTrue(decision["archive"])
        self.assertTrue(decision["db_write"])

    def test_malformed_hash_rejected(self):
        with self.assertRaises(ValueError):
            classify_revision(self.a, "bogus")


if __name__=="__main__":
    unittest.main()
