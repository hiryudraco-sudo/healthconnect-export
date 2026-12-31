"""Local synthetic-only content-addressed archive prototype.

NO Drive, Cloud, Supabase, network calls or production data handling.
The hash-derived filename is immutable; different bytes always get separate objects.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path


class ArchiveIntegrityError(ValueError):
    pass


def archive_synthetic_bytes(root: Path, content: bytes) -> tuple[str, bool]:
    """Append-only object: (SHA-256, created), never replace an existing object.

    A real implementation must also handle object storage permissions, ACL,
    retention, IAM, provider generation preconditions and auditing.
    """
    digest = hashlib.sha256(content).hexdigest()
    directory = root / "sha256" / digest[:2]
    directory.mkdir(parents=True, exist_ok=True)
    target = directory / digest
    if target.exists():
        if hashlib.sha256(target.read_bytes()).hexdigest() != digest:
            raise ArchiveIntegrityError("Existing archived object fails checksum")
        return digest, False
    # Exclusive creation prevents accidental replacement, even on parallel runs.
    try:
        fd = os.open(target, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o400)
    except FileExistsError:
        if hashlib.sha256(target.read_bytes()).hexdigest() != digest:
            raise ArchiveIntegrityError("Concurrent object fails checksum")
        return digest, False
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(content)
            stream.flush()
            os.fsync(stream.fileno())
        target.chmod(0o400)
    except Exception:
        target.unlink(missing_ok=True)
        raise
    if hashlib.sha256(target.read_bytes()).hexdigest() != digest:
        raise ArchiveIntegrityError("Written object fails checksum")
    return digest, True


def verify_synthetic_archive(root: Path, digest: str) -> bool:
    if len(digest) != 64 or any(c not in "0123456789abcdef" for c in digest):
        return False
    path = root / "sha256" / digest[:2] / digest
    return path.is_file() and hashlib.sha256(path.read_bytes()).hexdigest() == digest
