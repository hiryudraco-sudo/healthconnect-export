"""Candidate remote content-addressed archive protocol; NO deployment and NO bucket creation.

Designed for a private Cloud Storage bucket with provider-enforced conditional
creation (if_generation_match=0). Storage or budget approval is REQUIRED before use.
The injected bucket matches Google Cloud Storage Bucket.blob, but all CI tests use
an in-memory fake. This module imports no SDK, holds no credentials and performs
no network access until called with a real bucket object.
"""
from __future__ import annotations

import hashlib


class ArchiveCorruption(ValueError):
    pass


def _is_precondition_failed(error: BaseException) -> bool:
    # Google API core's google.api_core.exceptions.PreconditionFailed sets code 412.
    # Avoid a hard dependency when executing synthetic tests.
    value = getattr(error, "code", None)
    if callable(value):
        value = value()
    return value == 412 or error.__class__.__name__ == "PreconditionFailed"


def store_verified(bucket: object, content: bytes) -> dict:
    """Create-only, re-read and checksum; never overwrite an existing version.

    The caller must pass a PRIVATE bucket with suitable IAM. An object prefix
    without Object Retention Lock is NOT a regulatory WORM guarantee: accounts
    with delete privileges can still remove objects. Restrict delete separately.
    """
    digest = hashlib.sha256(content).hexdigest()
    object_name = f"vitalink/sha256/{digest[:2]}/{digest}"
    blob = bucket.blob(object_name)
    created = False
    try:
        blob.upload_from_string(
            content,
            content_type="application/json",
            if_generation_match=0,
            checksum="auto",
        )
        created = True
    except Exception as exc:
        if not _is_precondition_failed(exc):
            raise
    stored = blob.download_as_bytes()
    if hashlib.sha256(stored).hexdigest() != digest:
        raise ArchiveCorruption(f"Checksum mismatch: {object_name}")
    return {"object_name": object_name, "raw_sha256": digest, "created": created}
