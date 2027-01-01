#!/usr/bin/env python3
"""Vitalink GCS provisioning: safe preflight, explicit --apply, no IAM/purge changes.

Requires operator gcloud in a terminal authenticated to project billing owner.
Default is PLAN ONLY; creation never runs without an explicit --apply.
"""
from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys

PROJECT = "briefing-copilote"
PROJECT_NUMBER = "522755099589"
BUCKET = "briefing-copilote-vitalink-522755099589"
REGION = "europe-west1"


def gcloud_json(*args: str) -> dict:
    run = subprocess.run(["gcloud", *args, "--format=json"],
                         capture_output=True, text=True, check=True)
    data = json.loads(run.stdout)
    if not isinstance(data, dict):
        raise ValueError("Unexpected gcloud output")
    return data


def verify_project(metadata: dict) -> None:
    if metadata.get("projectId") != PROJECT or str(metadata.get("projectNumber")) != PROJECT_NUMBER:
        raise ValueError("GCP project ID or number does not match approved shared project")


def check_existing(metadata: dict) -> None:
    loc = str(metadata.get("location") or "").lower()
    klass = str(metadata.get("storageClass") or "").upper()
    access = metadata.get("iamConfiguration") or {}
    uniform = access.get("uniformBucketLevelAccess") or {}
    if loc != REGION or klass != "STANDARD" or uniform.get("enabled") is not True:
        raise ValueError("Existing bucket does not match approved location/class/UBLA")
    if access.get("publicAccessPrevention") != "enforced":
        raise ValueError("Existing bucket public access prevention not enforced")


def planned_command() -> list[str]:
    return [
        "gcloud", "storage", "buckets", "create", f"gs://{BUCKET}",
        f"--project={PROJECT}",
        f"--location={REGION}",
        "--default-storage-class=STANDARD",
        "--uniform-bucket-level-access",
        "--public-access-prevention",
        # No lifecycle policy, IAM delegation, versioning or soft-delete override.
        # Default Google Cloud soft-delete policy must be reviewed separately.
    ]


def provision(*, apply: bool = False) -> dict:
    verify_project(gcloud_json("projects", "describe", PROJECT))
    # Name lookup is intentionally read-only. Distinguish absent from inaccessible:
    # a failed describe can be 404, 403 or transport failure; never guess.
    result = subprocess.run(
        ["gcloud", "storage", "buckets", "describe", f"gs://{BUCKET}", "--format=json"],
        capture_output=True, text=True,
    )
    if result.returncode == 0:
        data = json.loads(result.stdout)
        check_existing(data)
        return {
            "status": "EXISTS_ALREADY_VERIFIED",
            "bucket": BUCKET,
            "project": PROJECT,
            "mutations": 0,
            "note": "Object permissions, IAM, lifecycle, soft-delete and cost still require review.",
        }
    failure = (result.stderr or "").lower()
    # Do NOT create on ambiguous network/403/other failure.
    if not re.search(r"(404|not found|does not exist)", failure):
        raise RuntimeError("Bucket lookup inconclusive (not confirmed 404); creation refused")
    if not apply:
        return {
            "status": "READY_FOR_EXPLICIT_CREATION",
            "bucket": BUCKET,
            "project": PROJECT,
            "planned_command": planned_command(),
            "mutations": 0,
            "note": "No bucket was created; run again with --apply after reviewing the plan.",
        }

    subprocess.run(planned_command(), check=True)
    verified = gcloud_json("storage", "buckets", "describe", f"gs://{BUCKET}")
    check_existing(verified)
    return {
        "status": "CREATED_AND_VERIFIED",
        "bucket": BUCKET,
        "project": PROJECT,
        "location": verified.get("location"),
        "storage_class": verified.get("storageClass"),
        "mutations": 1,
        "note": "No IAM role, lifecycle, retention, object or Supabase resource created.",
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true", help="Actually create new bucket")
    args = parser.parse_args()
    try:
        report = provision(apply=args.apply)
    except (OSError, ValueError, RuntimeError, subprocess.CalledProcessError) as exc:
        # Do not log gcloud error bodies: they may contain identity information.
        print(json.dumps({"status": "BLOCKED", "error_type": type(exc).__name__,
                          "mutations_confirmed": "unknown_if_gcloud_create_was_attempted",
                          "next_step": "Read bucket metadata manually before retrying."}))
        return 2
    print(json.dumps(report, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
