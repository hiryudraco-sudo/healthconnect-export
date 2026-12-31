#!/usr/bin/env python3
"""Read-only Google Cloud Storage metadata audit for existing briefing buckets.

Requires operator gcloud ADC or Cloud Shell. Reads ONLY bucket configuration and
bucket IAM; never lists, downloads, uploads or deletes objects. No secrets or
principal identities are printed or stored by the script.
"""
from __future__ import annotations

import argparse
import json
import subprocess
import sys

from gcs_preflight import evaluate_bucket

CANDIDATES = (
    "briefing-copilote-gmail-state-522755099589",
    "briefing-copilote-yahoo-state-522755099589",
)


def normalize_metadata(obj: dict) -> dict:
    versioning = obj.get("versioning") or {}
    iam = obj.get("iamConfiguration") or {}
    ubla = iam.get("uniformBucketLevelAccess") or {}
    rp = obj.get("retentionPolicy") or {}
    soft = obj.get("softDeletePolicy") or {}
    lifecycle = obj.get("lifecycle") or {}
    rules = lifecycle.get("rule") or []
    return {
        "location": obj.get("location"),
        "storage_class": obj.get("storageClass"),
        "uniform_bucket_level_access": ubla.get("enabled") is True,
        "retention_period_seconds": int(rp.get("retentionPeriod") or 0),
        "soft_delete_retention_seconds": int(soft.get("retentionDurationSeconds") or 0),
        "versioning_enabled": versioning.get("enabled") is True,
        "retention_locked": rp.get("isLocked") is True,
        "public_access_prevention": (iam.get("publicAccessPrevention") or "unknown"),
        "lifecycle_rules": [
            {
                "type": (rule.get("action") or {}).get("type"),
                "age_days": (rule.get("condition") or {}).get("age"),
                "prefixes": (rule.get("condition") or {}).get("matchesPrefix", []),
            }
            for rule in rules
        ],
    }


def audit(name: str, bucket: dict, iam: dict, *, ttl_days: int = 14) -> dict:
    meta = normalize_metadata(bucket)
    preflight = evaluate_bucket(meta, ttl_days=ttl_days)
    conditions = [
        {
            "role": binding.get("role"),
            "has_condition": bool(binding.get("condition")),
        }
        for binding in (iam.get("bindings") or [])
    ]
    risks = []
    if meta["retention_locked"]:
        risks.append("Bucket retention is locked; do not attempt changes")
    if meta["public_access_prevention"] not in ("enforced", "inherited"):
        risks.append("Public access prevention must be reviewed")
    if any(not (r["prefixes"] and all(p.startswith("vitalink/") for p in r["prefixes"]))
           for r in meta["lifecycle_rules"]):
        risks.append("Shared briefing lifecycle rules present; never replace the full policy")
    return {
        "bucket": name,
        "location": preflight["location"],
        "storage_class": meta["storage_class"],
        "uniform_bucket_level_access": meta["uniform_bucket_level_access"],
        "public_access_prevention": meta["public_access_prevention"],
        "retention_period_seconds": meta["retention_period_seconds"],
        "retention_locked": meta["retention_locked"],
        "soft_delete_retention_seconds": meta["soft_delete_retention_seconds"],
        "versioning_enabled": meta["versioning_enabled"],
        "lifecycle_rules": meta["lifecycle_rules"],
        "iam_binding_summary_without_members": conditions,
        "candidate_eligible_for_review": preflight["eligible_for_review"],
        "blockers": preflight["blockers"],
        "warnings": preflight["warnings"] + risks,
        "read_only": True,
    }


def read_gcloud_json(args: list[str]) -> dict:
    completed = subprocess.run(args, check=True, capture_output=True, text=True)
    parsed = json.loads(completed.stdout)
    if not isinstance(parsed, dict):
        raise ValueError("Unexpected gcloud output")
    return parsed


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bucket", action="append", choices=CANDIDATES,
                        help="Existing bucket; defaults to both documented candidates")
    parser.add_argument("--ttl-days", type=int, default=14,
                        help="Proposed retention only; does not change policy")
    args = parser.parse_args()
    outputs = []
    for name in args.bucket or CANDIDATES:
        try:
            bucket = read_gcloud_json([
                "gcloud", "storage", "buckets", "describe", f"gs://{name}", "--format=json"
            ])
            try:
                iam = read_gcloud_json([
                    "gcloud", "storage", "buckets", "get-iam-policy", f"gs://{name}", "--format=json"
                ])
            except (subprocess.CalledProcessError, json.JSONDecodeError, ValueError, OSError):
                # An operator may have storage.buckets.get but no getIamPolicy.
                # Preserve verifiable metadata and mark IAM unverified.
                item = audit(name, bucket, {}, ttl_days=args.ttl_days)
                item["iam_status"] = "UNVERIFIED_INSUFFICIENT_READ_PERMISSION"
                item["iam_binding_summary_without_members"] = []
                item["candidate_eligible_for_review"] = False
                item["blockers"].append("Bucket IAM policy not readable with current identity")
                outputs.append(item)
                continue
            item = audit(name, bucket, iam, ttl_days=args.ttl_days)
            item["iam_status"] = "READ_ONLY_VERIFIED"
            outputs.append(item)
        except (subprocess.CalledProcessError, json.JSONDecodeError, ValueError, OSError) as exc:
            outputs.append({
                "bucket": name, "status": "UNVERIFIED",
                "error_type": type(exc).__name__,
                "read_only": True,
            })
    print(json.dumps({"audit_version": "vitalink-gcs-readonly-v1",
                      "buckets": outputs, "mutations": 0}, indent=2))
    return 0 if all(x.get("candidate_eligible_for_review") for x in outputs) else 2


if __name__ == "__main__":
    sys.exit(main())
