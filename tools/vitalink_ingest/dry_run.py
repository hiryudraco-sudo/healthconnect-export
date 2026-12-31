#!/usr/bin/env python3
"""Vitalink C1 validation + dry-run: read local JSON, emit proposed metrics. NEVER writes."""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import sys
from datetime import date, datetime
from pathlib import Path
from zoneinfo import ZoneInfo

SOURCE = "com.huami.watch.hmwatchmanager"
CONTRACT = "vitalink-zepp-daily-v1"
VOLATILE_METADATA = {"export_timestamp"}
SPECS = {
    "zepp_daily_steps": ("steps", "total_steps", "steps", "P1"),
    "zepp_sleep_asleep_minutes": ("sleep", "sleep_duration_minutes", "min", "P1"),
    "zepp_sleep_session_minutes": ("sleep", "total_duration_minutes", "min", "P1"),
    "zepp_hrv_rmssd_mean_ms": ("heart_rate_variability_rmssd", "avg_rmssd_ms", "ms", "P1"),
    "zepp_hrv_rmssd_samples": ("heart_rate_variability_rmssd", "records_count", "count", "P1"),
    "zepp_resting_hr_mean_bpm": ("resting_heart_rate", "avg_bpm", "bpm", "P1"),
    "zepp_resting_hr_samples": ("resting_heart_rate", "records_count", "count", "P1"),
    "zepp_daily_hr_mean_bpm": ("heart_rate", "avg_bpm", "bpm", "P2"),
    "zepp_daily_hr_samples": ("heart_rate", "records_count", "count", "P2"),
    "zepp_spo2_mean_pct": ("oxygen_saturation", "percentage", "%", "P2"),
    "zepp_spo2_samples": ("oxygen_saturation", "records_count", "count", "P2"),
    "zepp_resp_rate_mean_bpm": ("respiratory_rate", "rate", "breaths/min", "P2"),
    "zepp_resp_rate_samples": ("respiratory_rate", "records_count", "count", "P2"),
}
STAGES = {
    "Light sleep": "zepp_sleep_light_minutes",
    "Deep sleep": "zepp_sleep_deep_minutes",
    "REM sleep": "zepp_sleep_rem_minutes",
    "Awake": "zepp_sleep_awake_minutes",
}


class InvalidExport(ValueError):
    """Quarantine export rather than silently integrating invalid source data."""


def need(ok: bool, message: str) -> None:
    if not ok:
        raise InvalidExport(message)


def number(value: object, name: str, *, integer: bool = False) -> int | float:
    need(type(value) in (int, float), f"{name}: must be numeric")
    need(math.isfinite(value), f"{name}: must be finite")
    if integer:
        need(type(value) is int, f"{name}: must be an integer")
    need(value >= 0, f"{name}: must not be negative")
    return value


def canonical(obj: object) -> bytes:
    return json.dumps(obj, sort_keys=True, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode()


def semantic_content(obj: dict) -> dict:
    clone = dict(obj)
    meta = dict(clone.get("metadata", {}))
    for k in VOLATILE_METADATA:
        meta.pop(k, None)
    clone["metadata"] = meta
    return clone


def prepare(source_bytes: bytes, *, level: str = "P2") -> dict:
    need(len(source_bytes) <= 5_000_000, "file exceeds 5MB")
    try:
        payload = json.loads(source_bytes)
    except (ValueError, UnicodeDecodeError) as exc:
        raise InvalidExport(f"invalid JSON/UTF-8: {exc}") from exc
    need(isinstance(payload, dict), "JSON root must be object")
    day = payload.get("date")
    need(isinstance(day, str), "date missing")
    try:
        parsed_day = date.fromisoformat(day)
    except ValueError as exc:
        raise InvalidExport("date invalid") from exc
    need(parsed_day.isoformat() == day, "date must be ISO YYYY-MM-DD")
    need(parsed_day <= datetime.now(ZoneInfo("Europe/Paris")).date(), "date must not be in future")
    meta = payload.get("metadata")
    need(isinstance(meta, dict), "metadata missing")
    need(meta.get("app_version") == "1.14", "app_version not homologated")
    need(meta.get("timezone") == "Europe/Paris", "unexpected timezone")
    timestamp = meta.get("export_timestamp")
    need(isinstance(timestamp, str), "export_timestamp missing")
    try:
        datetime.fromisoformat(timestamp)
    except ValueError as exc:
        raise InvalidExport("export_timestamp invalid") from exc
    prov = payload.get("provenance")
    need(isinstance(prov, dict), "provenance missing")
    need(prov.get("selection_mode") == "explicit", "source selection not explicit")
    need(prov.get("selected_source") == SOURCE, "non-Zepp source selected")
    by_type = prov.get("sources_by_type")
    need(isinstance(by_type, dict), "sources_by_type missing")
    for section, origins in by_type.items():
        need(isinstance(origins, list) and origins == [SOURCE], f"{section}: provenance not Zepp-exclusive")
    output = []
    warnings = []

    def emit(metric: str, value: object, unit: str, priority: str) -> None:
        n = number(value, metric, integer=unit in ("steps", "min", "count"))
        if priority == "P2" and level == "P1":
            return
        output.append({
            "metric_name": metric,
            "value_numeric": n,
            "unit": unit,
            "measurement_date": day,
            "logical_key": f"vitalink:zepp:{day}:{metric}:v1",
            "source_package": SOURCE,
        })

    for metric, (section, field, unit, priority) in SPECS.items():
        if section not in payload:
            continue
        need(by_type.get(section) == [SOURCE], f"{section}: missing source provenance")
        data = payload[section]
        need(isinstance(data, dict), f"{section}: must be object")
        if field in data:
            emit(metric, data[field], unit, priority)
        elif priority == "P1":
            warnings.append(f"{section}.{field}: absent")

    if "sleep" in payload:
        sleep = payload["sleep"]
        need(isinstance(sleep.get("sleep_stages"), dict), "sleep stages missing")
        stages = sleep["sleep_stages"]
        need(all(k in stages for k in STAGES), "sleep stage missing")
        for stage, metric in STAGES.items():
            emit(metric, stages[stage], "min", "P1")
        awake = number(stages["Awake"], "awake", integer=True)
        asleep = sum(number(stages[k], k, integer=True) for k in ("Light sleep", "Deep sleep", "REM sleep"))
        sleep_minutes = number(sleep.get("sleep_duration_minutes"), "sleep.sleep_duration_minutes", integer=True)
        session_minutes = number(sleep.get("total_duration_minutes"), "sleep.total_duration_minutes", integer=True)
        need(sleep_minutes == asleep, "asleep duration vs stages mismatch")
        need(session_minutes >= asleep, "sleep session too short")
        if session_minutes != awake + asleep:
            warnings.append("sleep stages differ from session minutes; verify rounding")

    for section, data in payload.items():
        if isinstance(data, dict):
            for field in ("readings", "samples"):
                for item in data.get(field, []):
                    need(isinstance(item, dict), f"{section}.{field}: malformed reading")
                    need(item.get("source") == SOURCE, f"{section}.{field}: non-Zepp sample")
    # Metadata timestamp changes at every re-export: only the raw hash should change.
    raw_hash = hashlib.sha256(source_bytes).hexdigest()
    semantic_hash = hashlib.sha256(canonical(semantic_content(payload))).hexdigest()
    output.sort(key=lambda x: x["metric_name"])
    return {
        "status": "DRY_RUN_ONLY",
        "contract_version": CONTRACT,
        "measurement_date": day,
        "raw_sha256": raw_hash,
        "semantic_sha256": semantic_hash,
        "metric_plan": output,
        "warnings": warnings,
        "writes_performed": 0,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("json_file", type=Path)
    parser.add_argument("--level", choices=("P1", "P2"), default="P2")
    parser.add_argument("--out", type=Path, help="Local output only; contains health-derived aggregates")
    args = parser.parse_args()
    try:
        result = prepare(args.json_file.read_bytes(), level=args.level)
    except (OSError, InvalidExport) as exc:
        print(f"QUARANTINE: {exc}", file=sys.stderr)
        return 2
    serialized = json.dumps(result, indent=2, ensure_ascii=False)
    if args.out:
        args.out.write_text(serialized + "\n", encoding="utf-8")
        print(f"DRY_RUN_ONLY: {len(result['metric_plan'])} candidate metrics; {len(result['warnings'])} warnings")
    else:
        print(serialized)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
