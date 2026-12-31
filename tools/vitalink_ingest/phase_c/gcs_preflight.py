"""Read-only preflight interpretation for EXISTING European Cloud Storage buckets.

No SDK, network, credentials or side effects. Feed sanitized bucket metadata from
Cloud Shell or an operator. This can only flag constraints, not certify IAM.
"""
from __future__ import annotations


def evaluate_bucket(meta: dict, *, ttl_days: int = 14) -> dict:
    location = str(meta.get("location") or "").upper()
    storage_class = str(meta.get("storage_class") or "").upper()
    ubla = meta.get("uniform_bucket_level_access")
    retention_seconds = int(meta.get("retention_period_seconds") or 0)
    soft_delete_seconds = int(meta.get("soft_delete_retention_seconds") or 0)
    versioning = bool(meta.get("versioning_enabled"))
    warnings = []
    blockers = []
    is_eu = location == "EU" or location.startswith("EUROPE-")
    if not is_eu:
        blockers.append("Bucket location is not verified European")
    if ubla is not True:
        blockers.append("Uniform bucket-level access not confirmed")
    if retention_seconds > ttl_days * 86400:
        blockers.append("Existing bucket retention prevents requested short purge")
    if not 1 <= ttl_days <= 90:
        blockers.append("Proposed TTL outside reviewed bounds (1–90 days)")
    if storage_class != "STANDARD":
        warnings.append("Existing non-Standard class may incur minimum-storage-duration charges")
    if versioning:
        warnings.append("Versioning may create noncurrent copies after deletion")
    if soft_delete_seconds:
        warnings.append("Soft delete extends effective data persistence after lifecycle purge")
    warnings.append("Explicit check required: IAM scoped to managed folder/prefix, no delete for writer")
    warnings.append("Explicit check required: retain existing lifecycle rules for briefing")
    warnings.append("Explicit check required: no bucket lock or legal hold blocks purge")
    return {
        "eligible_for_review": not blockers,
        "location": location,
        "ttl_days_proposal": ttl_days,
        "blockers": blockers,
        "warnings": warnings,
        "read_only": True,
    }
