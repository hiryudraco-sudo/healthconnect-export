#!/usr/bin/env python3
"""Vitalink GCS functional qualification under the DEDICATED service identity.

Read-only preflight by default. --apply creates ONE small synthetic object,
verifies its SHA-256, tests create-if-absent protection, and checks effective
permissions without ever attempting deletion or changing IAM. No key files.
Cloud Shell requires ability to IMPERSONATE the service account (Token Creator);
if unavailable, STOP rather than using the human account as a substitute.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import subprocess
import sys
import urllib.parse
import urllib.request
from urllib.error import HTTPError, URLError

PROJECT = "briefing-copilote"
BUCKET = "briefing-copilote-vitalink-522755099589"
SA = f"vitalink-ingest@{PROJECT}.iam.gserviceaccount.com"
BRIEFING = (
    "briefing-copilote-gmail-state-522755099589",
    "briefing-copilote-yahoo-state-522755099589",
)
PERMISSIONS = (
    "storage.objects.create", "storage.objects.get",
    "storage.objects.list", "storage.objects.delete",
    "storage.buckets.update", "storage.buckets.setIamPolicy",
)
DATA = b'{"fixture":"vitalink-phase-c","synthetic":true,"date":"2027-01-01"}\n'
DIGEST = hashlib.sha256(DATA).hexdigest()
OBJECT = f"vitalink/qualification/sha256/{DIGEST}"


class QualificationBlocked(RuntimeError):
    pass


def run(cmd: list[str], *, data: bytes | None = None) -> subprocess.CompletedProcess:
    return subprocess.run(cmd, input=data, capture_output=True, check=False)


def impersonated_gcloud(*args: str) -> list[str]:
    return ["gcloud", f"--impersonate-service-account={SA}", *args]


def token() -> str:
    p = run(impersonated_gcloud("auth", "print-access-token"))
    if p.returncode != 0:
        raise QualificationBlocked(
            "Cannot impersonate dedicated service account (Token Creator may be missing). "
            "No GCS objects have been written."
        )
    t = p.stdout.decode("utf-8").strip()
    if not t or "\n" in t:
        raise QualificationBlocked("Token response invalid")
    return t


def test_permissions(access_token: str, bucket: str) -> set[str] | None:
    query = urllib.parse.urlencode([("permissions", x) for x in PERMISSIONS])
    url = f"https://storage.googleapis.com/storage/v1/b/{bucket}/iam/testPermissions?{query}"
    request = urllib.request.Request(url, headers={"Authorization": f"Bearer {access_token}"})
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            result = json.load(response)
    except HTTPError as exc:
        # A denied request to the OTHER bucket is evidence of no visibility,
        # but not a proof of every possible permission. Do not silently pass.
        if exc.code in (403, 404) and bucket in BRIEFING:
            return None
        raise QualificationBlocked(f"IAM permissions query failed on target bucket: HTTP {exc.code}") from exc
    except (OSError, URLError, ValueError) as exc:
        raise QualificationBlocked("IAM permission query failed, cannot proceed") from exc
    return set(result.get("permissions") or [])


def verify_permissions(access_token: str) -> dict:
    own = test_permissions(access_token, BUCKET)
    if own is None or not {"storage.objects.create", "storage.objects.get"}.issubset(own):
        raise QualificationBlocked("Dedicated account lacks required object creation/read permissions")
    forbidden = set(PERMISSIONS) - {"storage.objects.create", "storage.objects.get", "storage.objects.list"}
    if own & forbidden:
        raise QualificationBlocked("Dedicated account has delete or administrative permissions: abort")
    briefing = {}
    for bucket in BRIEFING:
        rights = test_permissions(access_token, bucket)
        if rights and rights.intersection({"storage.objects.create", "storage.objects.get",
                                            "storage.objects.list", "storage.objects.delete"}):
            raise QualificationBlocked("Vitalink account has unexpected access to a briefing bucket")
        briefing[bucket] = "NO_PERMISSIONS" if rights == set() else "NOT_READABLE_REQUIRES_IAM_AUDIT"
    return {
        "bucket": BUCKET, "service_account": SA,
        "granted_target_permissions": sorted(own),
        "delete_permission": False, "briefing": briefing,
    }


def upload_synthetic() -> str:
    p = run(impersonated_gcloud(
        "storage", "cp", "-", f"gs://{BUCKET}/{OBJECT}",
        "--if-generation-match=0",
        "--content-type=application/json",
    ), data=DATA)
    if p.returncode != 0:
        raise QualificationBlocked("Synthetic create-only upload FAILED; inspect permissions. No retry loop.")
    return "CREATED"


def verify_readback() -> None:
    p = run(impersonated_gcloud("storage", "cat", f"gs://{BUCKET}/{OBJECT}"))
    if p.returncode != 0:
        raise QualificationBlocked("Readback under service identity FAILED")
    if hashlib.sha256(p.stdout).hexdigest() != DIGEST:
        raise QualificationBlocked("SHA-256 mismatch; synthetic object cannot be qualified")


def verify_no_overwrite() -> None:
    p = run(impersonated_gcloud(
        "storage", "cp", "-", f"gs://{BUCKET}/{OBJECT}",
        "--if-generation-match=0",
        "--content-type=application/json",
    ), data=DATA)
    if p.returncode == 0:
        raise QualificationBlocked("SECOND creation unexpectedly succeeded: create-only protection failed")
    # Cloud Storage precondition failures normally return 412; do not treat 403
    # or transient failures as evidence of correct immutability.
    stderr = p.stderr.decode("utf-8", errors="replace").lower()
    if not ("412" in stderr or "precondition" in stderr):
        raise QualificationBlocked("Second write refused, but cause not verified as 412 precondition")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true", help="Write one synthetic object only")
    args = parser.parse_args()
    state = {"status": "BLOCKED", "writes": 0, "deletes": 0, "object_sha256": DIGEST}
    try:
        access_token = token()  # No persistent credential.
        permissions = verify_permissions(access_token)
        state["access"] = permissions
        if not args.apply:
            state["status"] = "READY_FOR_SYNTHETIC_TEST"
        else:
            state["writes"] = 1 if upload_synthetic() == "CREATED" else 0
            verify_readback()
            verify_no_overwrite()
            state["status"] = "QUALIFIED_SYNTHETIC_OBJECT"
            state["readback_sha256_verified"] = True
            state["create_only_precondition_verified"] = True
    except QualificationBlocked as exc:
        state["blocker"] = str(exc)
    print(json.dumps(state, indent=2))
    return 0 if state["status"] in ("READY_FOR_SYNTHETIC_TEST", "QUALIFIED_SYNTHETIC_OBJECT") else 2


if __name__ == "__main__":
    sys.exit(main())
