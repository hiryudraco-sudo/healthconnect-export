"""Plan-only safe lifecycle patch for a shared Cloud Storage bucket.

NEVER calls Google APIs. Existing lifecycle rules are preserved byte-for-byte
as Python dicts. The returned list is a proposal for human review, NOT applied.
"""
from __future__ import annotations

import copy

PREFIX = "vitalink/sha256/"


class ConflictingLifecycle(ValueError):
    pass


def proposed_rules(existing_rules: list[dict], *, days: int = 14) -> list[dict]:
    if not isinstance(existing_rules, list) or not 1 <= days <= 90:
        raise ValueError("Invalid lifecycle rules or retention period")
    result = copy.deepcopy(existing_rules)
    relevant = [
        rule for rule in result
        if PREFIX in rule.get("condition", {}).get("matchesPrefix", [])
    ]
    intended = {
        "action": {"type": "Delete"},
        "condition": {"age": days, "matchesPrefix": [PREFIX]},
    }
    if relevant:
        if len(relevant) == 1 and relevant[0] == intended:
            return result
        raise ConflictingLifecycle("Existing rule for Vitalink prefix requires manual review")
    result.append(intended)
    return result
