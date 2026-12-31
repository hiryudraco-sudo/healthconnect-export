"""Shared-bucket lifecycle planning, without deleting or modifying any objects."""
import unittest
from gcs_lifecycle_plan import proposed_rules, ConflictingLifecycle


class LifecyclePlanTests(unittest.TestCase):
    def test_existing_briefing_rules_are_preserved(self):
        briefing = [{"action":{"type":"Delete"}, "condition":{
            "age": 5, "matchesPrefix":["briefing/"]
        }}]
        result = proposed_rules(briefing, days=14)
        self.assertEqual(len(result), 2)
        self.assertEqual(result[0], briefing[0])
        self.assertEqual(briefing, [{
            "action":{"type":"Delete"}, "condition":{"age":5,"matchesPrefix":["briefing/"]}
        }])
        self.assertEqual(result[1]["condition"]["matchesPrefix"], ["vitalink/sha256/"])

    def test_repeat_is_noop(self):
        result = proposed_rules([], days=14)
        self.assertEqual(result, proposed_rules(result, days=14))

    def test_conflicting_existing_rule_rejected(self):
        with self.assertRaises(ConflictingLifecycle):
            proposed_rules([{
                "action":{"type":"Delete"},
                "condition":{"age":60,"matchesPrefix":["vitalink/sha256/"]}
            }],days=14)

    def test_mixed_prefix_rule_rejected_for_manual_review(self):
        with self.assertRaises(ConflictingLifecycle):
            proposed_rules([{
                "action":{"type":"Delete"},
                "condition":{"age":14,"matchesPrefix":["briefing/","vitalink/sha256/"]}
            }],days=14)


if __name__=="__main__":
    unittest.main()
