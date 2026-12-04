#!/usr/bin/env python3
"""P19.1: Official OMG DMN TCK case-key and outcome regression ratchet.

Locks the pinned official TCK revision, 3,437-case canonical `(entryId, caseId)`
inventory, and required 100.00% passing outcomes across all 7 execution backends
(with explicit 0-fallback enforcement for Spark SQL).
"""

from __future__ import annotations

import argparse
from collections import Counter
import csv
import hashlib
import json
from pathlib import Path
import sys
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_BASELINE = ROOT / "docs" / "assets" / "tck-ratchet-baseline-3437.json"
DEFAULT_SPARK_LEDGER = ROOT / "docs" / "assets" / "tck-accounting-sparksql-native.json"

ALL_SEVEN_BACKENDS = (
    "optimized-interpreter",
    "optimized-generated-java",
    "optimized-generated-portable-java",
    "dmnir-rust",
    "optimized-generated-sparksql-hybrid",
    "optimized-generated-grpc",
    "optimized-generated-typed-grpc",
)


def compute_inventory_sha256(case_keys: list[list[str]]) -> str:
    canonical = "\n".join(f"{entry}\t{case_id}" for entry, case_id in case_keys) + "\n"
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def build_baseline_from_accounting(accounting_data: dict[str, Any]) -> dict[str, Any]:
    """Extract the canonical sorted (entryId, caseId) inventory from a verified accounting JSON."""
    outcomes = accounting_data.get("outcomes", [])
    keys = sorted({(o["entryId"], o["caseId"]) for o in outcomes})
    case_keys = [[entry, case_id] for entry, case_id in keys]
    return {
        "schemaVersion": 1,
        "revision": accounting_data["revision"],
        "expectedCases": len(case_keys),
        "inventory": accounting_data["inventory"],
        "requiredBackends": list(ALL_SEVEN_BACKENDS),
        "sparkBackend": "optimized-generated-sparksql-hybrid",
        "inventorySha256": compute_inventory_sha256(case_keys),
        "cases": case_keys,
    }


def verify_baseline_integrity(baseline: dict[str, Any]) -> list[str]:
    """Verify the committed ratchet baseline file itself is internally consistent."""
    errors: list[str] = []
    cases = baseline.get("cases", [])
    expected = baseline.get("expectedCases")
    if not isinstance(cases, list) or len(cases) != expected:
        errors.append(f"Baseline expectedCases ({expected}) does not match cases length ({len(cases)})")
        return errors
    seen: set[tuple[str, str]] = set()
    for pair in cases:
        if not isinstance(pair, list) or len(pair) != 2 or not pair[0] or not pair[1]:
            errors.append(f"Malformed case key in baseline: {pair!r}")
            continue
        key = (pair[0], pair[1])
        if key in seen:
            errors.append(f"Duplicate case key in baseline: {key}")
        seen.add(key)
    actual_sha = compute_inventory_sha256(cases)
    if actual_sha != baseline.get("inventorySha256"):
        errors.append(
            f"Baseline inventorySha256 mismatch: expected {baseline.get('inventorySha256')}, got {actual_sha}"
        )
    if baseline.get("requiredBackends") != list(ALL_SEVEN_BACKENDS):
        errors.append("Baseline requiredBackends does not match the 7 canonical execution backends")
    return errors


def verify_accounting_json(
    baseline: dict[str, Any],
    accounting: dict[str, Any],
    expected_backend: str | None = None,
) -> list[str]:
    """Verify a Java/Spark/gRPC TCK accounting JSON against the locked ratchet baseline."""
    errors = verify_baseline_integrity(baseline)
    if errors:
        return errors

    expected_rev = baseline["revision"]
    if accounting.get("revision") != expected_rev:
        errors.append(f"TCK revision drift: expected {expected_rev}, got {accounting.get('revision')}")

    backends = accounting.get("backends", [])
    if not backends:
        errors.append("Accounting report declares no backends")
        return errors
    if expected_backend and backends != [expected_backend]:
        errors.append(f"Expected backend [{expected_backend}], got {backends}")

    for backend in backends:
        if backend not in baseline["requiredBackends"]:
            errors.append(f"Unknown or unratcheted backend: {backend}")

    baseline_keys = {(e, c) for e, c in baseline["cases"]}
    expected_total = len(baseline_keys)
    decoded = accounting.get("inventory", {}).get("decodedCases")
    if decoded != expected_total:
        errors.append(f"Denominator drift: expected {expected_total} decodedCases, got {decoded}")

    outcomes = accounting.get("outcomes", [])
    by_backend: dict[str, dict[tuple[str, str], dict[str, Any]]] = {b: {} for b in backends}
    status_counts: Counter[str] = Counter()

    for outcome in outcomes:
        b = outcome.get("backend")
        if b not in by_backend:
            errors.append(f"Outcome backend {b!r} not in declared backends {backends}")
            continue
        key = (outcome.get("entryId", ""), outcome.get("caseId", ""))
        if key in by_backend[b]:
            errors.append(f"Duplicate outcome for ({b}, {key[0]}, {key[1]})")
            continue
        by_backend[b][key] = outcome
        status_counts[outcome.get("status", "UNKNOWN")] += 1

    declared_counts = {k: v for k, v in accounting.get("statusCounts", {}).items() if v != 0}
    if dict(status_counts) != declared_counts:
        errors.append(f"statusCounts mismatch: declared {declared_counts}, observed {dict(status_counts)}")

    spark_backend = baseline.get("sparkBackend", "optimized-generated-sparksql-hybrid")
    for b, observed in by_backend.items():
        missing = sorted(baseline_keys - set(observed.keys()))
        extra = sorted(set(observed.keys()) - baseline_keys)
        if missing:
            errors.append(f"[{b}] Missing {len(missing)} baseline case(s), first: {missing[0]}")
        if extra:
            errors.append(f"[{b}] Unexpected {len(extra)} extra case(s), first: {extra[0]}")

        non_passed = [
            (k, o.get("status"), o.get("diagnostic", ""))
            for k, o in observed.items()
            if o.get("status") != "PASSED"
        ]
        if non_passed:
            first = non_passed[0]
            errors.append(
                f"[{b}] {len(non_passed)} non-PASSED case(s); first regression: "
                f"{first[0][0]}#{first[0][1]} -> {first[1]} ({first[2]})"
            )

        if b == spark_backend:
            fallbacks = [k for k, o in observed.items() if o.get("diagnostic") != "NATIVE"]
            if fallbacks:
                errors.append(
                    f"[{b}] {len(fallbacks)} non-NATIVE route(s) (0 fallback required); first: {fallbacks[0]}"
                )

    return errors


def verify_rust_tsv(baseline: dict[str, Any], tsv_path: Path) -> list[str]:
    """Verify a Rust TCK accounting TSV (`rust-tck-accounting.tsv`) against the 3,437-case baseline."""
    errors = verify_baseline_integrity(baseline)
    if errors:
        return errors

    baseline_keys = {(e, c) for e, c in baseline["cases"]}
    observed: dict[tuple[str, str], str] = {}

    with tsv_path.open("r", encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle, delimiter="\t")
        for row in reader:
            entry_id = row.get("entryId") or row.get("entry_id") or row.get("entry") or ""
            case_id = row.get("caseId") or row.get("case_id") or row.get("case") or ""
            status = (row.get("status") or "").strip().upper()
            key = (entry_id.replace("\\", "/"), case_id)
            if key in observed:
                errors.append(f"[dmnir-rust] Duplicate TSV outcome for {key}")
                continue
            observed[key] = status

    missing = sorted(baseline_keys - set(observed.keys()))
    extra = sorted(set(observed.keys()) - baseline_keys)
    if missing:
        errors.append(f"[dmnir-rust] Missing {len(missing)} baseline case(s), first: {missing[0]}")
    if extra:
        errors.append(f"[dmnir-rust] Unexpected {len(extra)} extra case(s), first: {extra[0]}")

    non_passed = [(k, s) for k, s in observed.items() if s != "PASSED"]
    if non_passed:
        errors.append(
            f"[dmnir-rust] {len(non_passed)} non-PASSED case(s); first: {non_passed[0][0]} -> {non_passed[0][1]}"
        )
    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify OMG DMN TCK regression ratchet (P19.1)")
    parser.add_argument("--baseline", type=Path, default=DEFAULT_BASELINE, help="Path to ratchet baseline JSON")
    parser.add_argument(
        "--generate-from",
        type=Path,
        help="Generate/refresh ratchet baseline JSON from a verified accounting JSON",
    )
    parser.add_argument("--accounting", type=Path, action="append", default=[], help="TCK accounting JSON to verify")
    parser.add_argument("--rust-tsv", type=Path, help="Optional Rust TCK accounting TSV to verify")
    parser.add_argument("--backend", type=str, help="Optional expected single backend name")
    args = parser.parse_args(argv)

    if args.generate_from:
        data = json.loads(args.generate_from.read_text(encoding="utf-8"))
        baseline = build_baseline_from_accounting(data)
        args.baseline.parent.mkdir(parents=True, exist_ok=True)
        args.baseline.write_text(json.dumps(baseline, indent=2) + "\n", encoding="utf-8", newline="\n")
        print(
            f"Generated TCK ratchet baseline: {args.baseline} "
            f"({baseline['expectedCases']} cases, rev {baseline['revision']}, sha256={baseline['inventorySha256'][:16]}...)"
        )
        return 0

    if not args.baseline.is_file():
        print(f"Error: baseline not found at {args.baseline}", file=sys.stderr)
        return 1

    baseline = json.loads(args.baseline.read_text(encoding="utf-8"))
    errors = verify_baseline_integrity(baseline)

    accounting_paths = args.accounting or ([DEFAULT_SPARK_LEDGER] if not args.rust_tsv else [])
    for path in accounting_paths:
        if not path.is_file():
            errors.append(f"Accounting file not found: {path}")
            continue
        data = json.loads(path.read_text(encoding="utf-8"))
        errors.extend(verify_accounting_json(baseline, data, expected_backend=args.backend))

    if args.rust_tsv:
        if not args.rust_tsv.is_file():
            errors.append(f"Rust TSV not found: {args.rust_tsv}")
        else:
            errors.extend(verify_rust_tsv(baseline, args.rust_tsv))

    if errors:
        print("TCK regression ratchet FAILED:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    checked = [p.name for p in accounting_paths] + ([args.rust_tsv.name] if args.rust_tsv else [])
    print(
        f"TCK regression ratchet PASSED: {baseline['expectedCases']} locked cases "
        f"(rev {baseline['revision'][:12]}, sha256={baseline['inventorySha256'][:16]}..., "
        f"checked={', '.join(checked)})."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
