"""Pure pre-archive decision for Vitalink cloud storage footprint minimization.

No cloud access. Production collector must fetch authoritative latest semantic
state from the transactional ledger, not rely on a volatile local cache.
"""


def classify_revision(latest_semantic_sha: str | None, incoming_semantic_sha: str) -> dict:
    if len(incoming_semantic_sha) != 64 or any(
        c not in "0123456789abcdef" for c in incoming_semantic_sha
    ):
        raise ValueError("Invalid semantic SHA-256")
    if latest_semantic_sha is None:
        return {"action": "FIRST_OBSERVATION", "archive": True, "db_write": True}
    if latest_semantic_sha == incoming_semantic_sha:
        return {"action": "SEMANTIC_NOOP", "archive": False, "db_write": False}
    return {"action": "CHANGED", "archive": True, "db_write": True}
