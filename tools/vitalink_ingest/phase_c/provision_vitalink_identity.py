#!/usr/bin/env python3
"""Dedicated Vitalink service-account / bucket IAM operator script.

Default mode reads project, service-account state, bucket metadata and bucket
IAM policy only. The --apply mode creates one service account if absent and
grants exactly two object-scoped roles on the Vitalink bucket. No keys, no
project-level IAM changes, no GCS objects, and no deletion.
"""
from __future__ import annotations

import argparse
import json
import subprocess
import sys

PROJECT = "briefing-copilote"
PROJECT_NUMBER = "522755099589"
BUCKET = "briefing-copilote-vitalink-522755099589"
SA_ID = "vitalink-ingest"
SA_EMAIL = f"{SA_ID}@{PROJECT}.iam.gserviceaccount.com"
MEMBER = f"serviceAccount:{SA_EMAIL}"
ROLES = ("roles/storage.objectCreator", "roles/storage.objectViewer")


def run_json(args: list[str]) -> dict:
    process = subprocess.run(args + ["--format=json"], capture_output=True, text=True, check=True)
    data = json.loads(process.stdout)
    if not isinstance(data, dict):
        raise ValueError("Unexpected gcloud output")
    return data


def assert_identity(project: dict, bucket: dict) -> None:
    if project.get("projectId") != PROJECT or str(project.get("projectNumber")) != PROJECT_NUMBER:
        raise ValueError("Unexpected GCP project")
    if bucket.get("name") != BUCKET or bucket.get("location", "").upper() != "EUROPE-WEST1":
        raise ValueError("Unexpected Vitalink bucket")
    klass = bucket.get("default_storage_class") or bucket.get("storageClass")
    if klass != "STANDARD" or bucket.get("public_access_prevention") != "enforced":
        raise ValueError("Bucket storage/security properties are not as approved")
    if bucket.get("uniform_bucket_level_access") is not True:
        raise ValueError("Uniform bucket-level access not enabled")


def existing_roles(iam: dict) -> set[str]:
    return {
        binding.get("role", "")
        for binding in iam.get("bindings", [])
        if MEMBER in binding.get("members", [])
    }


def assert_no_project_level_roles(project_iam: dict) -> None:
    for binding in project_iam.get("bindings", []):
        if MEMBER in binding.get("members", []):
            raise ValueError("Vitalink identity has project-level IAM bindings; manual review required")


def plan(project: dict, bucket: dict, iam: dict, account_exists: bool) -> dict:
    assert_identity(project, bucket)
    assigned = existing_roles(iam)
    unauthorized = assigned - set(ROLES)
    if unauthorized:
        raise ValueError("Dedicated identity has unexpected bucket-level roles; manual review required")
    return {
        "status": "READY" if assigned != set(ROLES) or not account_exists else "ALREADY_CONFIGURED",
        "project": PROJECT,
        "bucket": BUCKET,
        "service_account": SA_EMAIL,
        "create_service_account": not account_exists,
        "grant_roles": sorted(set(ROLES) - assigned),
        "no_deletion_role": True,
        "no_project_iam_change": True,
        "key_files_created": 0,
    }


def inspect_account() -> bool:
    # Must distinguish absence 404 from authorization error 403.
    proc = subprocess.run([
        "gcloud", "iam", "service-accounts", "describe", SA_EMAIL,
        f"--project={PROJECT}", "--format=json",
    ], capture_output=True, text=True)
    if proc.returncode == 0:
        body = json.loads(proc.stdout)
        if body.get("email") != SA_EMAIL:
            raise ValueError("Unexpected service-account identifier")
        return True
    lower = proc.stderr.lower()
    # gcloud may report NOT_FOUND (underscore), not only "not found".
    # Never mistake an authorization failure for a missing account.
    if ("403" in lower or "permission_denied" in lower
            or "permission denied" in lower or "forbidden" in lower):
        raise RuntimeError("Service account lookup denied: verify iam.serviceAccounts.get")
    if ("404" in lower or "not_found" in lower or "not found" in lower
            or "does not exist" in lower):
        return False
    raise RuntimeError("Account lookup error unclassified; run read-only gcloud describe")


def snapshot() -> tuple[dict, bool]:
    project = run_json(["gcloud", "projects", "describe", PROJECT])
    bucket = run_json(["gcloud", "storage", "buckets", "describe", f"gs://{BUCKET}"])
    account_exists = inspect_account()
    # Check inheritance too: a broad project-level grant would defeat isolation
    # even when this bucket's own policy has only narrow object roles.
    project_iam = run_json(["gcloud", "projects", "get-iam-policy", PROJECT])
    assert_no_project_level_roles(project_iam)
    policy = run_json(["gcloud", "storage", "buckets", "get-iam-policy", f"gs://{BUCKET}"])
    return plan(project, bucket, policy, account_exists), account_exists


def provision(apply: bool = False) -> dict:
    preview, account_exists = snapshot()
    if not apply or preview["status"] == "ALREADY_CONFIGURED":
        return {**preview, "mutations": 0}
    changes = 0
    if not account_exists:
        subprocess.run([
            "gcloud", "iam", "service-accounts", "create", SA_ID,
            f"--project={PROJECT}", "--display-name=Vitalink ingestion",
            "--description=Dedicated identity for Vitalink temporary GCS objects",
        ], capture_output=True, text=True, check=True)
        changes += 1
    for role in preview["grant_roles"]:
        subprocess.run([
            "gcloud", "storage", "buckets", "add-iam-policy-binding",
            f"gs://{BUCKET}", f"--member={MEMBER}", f"--role={role}",
        ], capture_output=True, text=True, check=True)
        changes += 1
    verified, _ = snapshot()
    if verified["status"] != "ALREADY_CONFIGURED":
        raise ValueError("IAM configuration not verified after changes")
    return {**verified, "status": "CONFIGURED_AND_VERIFIED", "mutations": changes}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true", help="Create account and bucket IAM bindings")
    args = parser.parse_args()
    try:
        result = provision(args.apply)
    except (OSError, ValueError, RuntimeError, subprocess.CalledProcessError) as exc:
        # Never output raw gcloud responses or IAM members.
        print(json.dumps({"status": "BLOCKED", "error_type": type(exc).__name__,
                          "next_step": "Inspect service account and bucket IAM read-only; do not blindly retry."}))
        return 2
    print(json.dumps(result, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
