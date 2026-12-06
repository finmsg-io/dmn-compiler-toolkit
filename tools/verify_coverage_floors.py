#!/usr/bin/env python3
"""Enforce per-module JaCoCo line-coverage floors calibrated from measured baselines.

Usage:
    python tools/verify_coverage_floors.py
    python tools/verify_coverage_floors.py --floors docs/assets/coverage-floors-1.4.json
    python tools/verify_coverage_floors.py --print-measured
"""

from __future__ import annotations

import argparse
import json
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_FLOORS_PATH = REPO_ROOT / "docs" / "assets" / "coverage-floors-1.4.json"


def read_jacoco_counters(jacoco_xml: Path) -> dict[str, dict[str, float | int]]:
    """Read report-level LINE and BRANCH counters from a JaCoCo XML file."""
    tree = ET.parse(jacoco_xml)
    root = tree.getroot()
    counters: dict[str, dict[str, float | int]] = {}
    for child in root:
        if child.tag == "counter":
            ctype = child.attrib.get("type", "")
            if ctype in ("LINE", "BRANCH"):
                missed = int(child.attrib["missed"])
                covered = int(child.attrib["covered"])
                total = missed + covered
                pct = round((covered / total) * 100.0, 2) if total > 0 else 0.0
                counters[ctype.lower()] = {
                    "covered": covered,
                    "missed": missed,
                    "total": total,
                    "percent": pct,
                }
    return counters


def verify_floors(
    repo_root: Path,
    floors_config: dict,
    allow_missing: bool = False,
) -> tuple[bool, list[dict]]:
    """Evaluate all configured module coverage floors against target/site/jacoco/jacoco.xml."""
    results: list[dict] = []
    ok = True
    for entry in floors_config.get("modules", []):
        module = entry["module"]
        min_line = entry.get("minLinePercent")
        if min_line is None:
            results.append(
                {
                    "module": module,
                    "status": "SKIPPED",
                    "reason": entry.get("reason", "generated-only or test-only module"),
                }
            )
            continue

        xml_path = repo_root / module / "target" / "site" / "jacoco" / "jacoco.xml"
        if not xml_path.is_file():
            status = "MISSING_ALLOWED" if allow_missing else "MISSING"
            if not allow_missing:
                ok = False
            results.append(
                {
                    "module": module,
                    "status": status,
                    "minLinePercent": min_line,
                    "jacocoXml": str(xml_path),
                }
            )
            continue

        counters = read_jacoco_counters(xml_path)
        line_info = counters.get("line", {"covered": 0, "missed": 0, "total": 0, "percent": 0.0})
        branch_info = counters.get("branch", {"covered": 0, "missed": 0, "total": 0, "percent": 0.0})
        actual_pct = float(line_info["percent"])
        passed = actual_pct + 1e-9 >= float(min_line)
        if not passed:
            ok = False
        results.append(
            {
                "module": module,
                "status": "PASS" if passed else "FAIL",
                "actualLinePercent": actual_pct,
                "minLinePercent": float(min_line),
                "lineCovered": int(line_info["covered"]),
                "lineTotal": int(line_info["total"]),
                "branchPercent": float(branch_info["percent"]),
            }
        )
    return ok, results


def print_measured(repo_root: Path, modules: list[str]) -> None:
    print(f"{'Module':<28} {'Line %':>8} {'Covered/Total':>15} {'Branch %':>10}")
    print("-" * 66)
    for mod in modules:
        xml_path = repo_root / mod / "target" / "site" / "jacoco" / "jacoco.xml"
        if not xml_path.is_file():
            print(f"{mod:<28} {'N/A':>8} {'(no jacoco.xml)':>15} {'N/A':>10}")
            continue
        c = read_jacoco_counters(xml_path)
        line = c.get("line", {"covered": 0, "total": 0, "percent": 0.0})
        branch = c.get("branch", {"percent": 0.0})
        ratio = f"{line['covered']}/{line['total']}"
        print(f"{mod:<28} {line['percent']:>7.2f}% {ratio:>15} {branch['percent']:>9.2f}%")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify per-module JaCoCo line-coverage floors.")
    parser.add_argument("--floors", type=Path, default=DEFAULT_FLOORS_PATH)
    parser.add_argument("--repo-root", type=Path, default=REPO_ROOT)
    parser.add_argument("--allow-missing", action="store_true")
    parser.add_argument("--print-measured", action="store_true")
    args = parser.parse_args(argv)

    if args.print_measured:
        default_modules = [
            "dmn-protobuf",
            "dmn-ir-protobuf",
            "dmn-ir-codec",
            "dmn-frontend-xml",
            "dmn-frontend-dsl",
            "dmn-feel-parser",
            "dmn-semantic-analysis",
            "dmn-runtime-ir",
            "dmn-runtime",
            "dmn-optimizer",
            "dmn-compiler",
            "dmn-lsp",
            "dmn-generator-java",
            "dmn-generator-sparksql",
            "dmn-grpc",
            "dmn-smoke-test",
        ]
        print_measured(args.repo_root, default_modules)
        return 0

    config = json.loads(args.floors.read_text(encoding="utf-8"))
    ok, results = verify_floors(args.repo_root, config, allow_missing=args.allow_missing)
    print(f"{'Module':<28} {'Status':<10} {'Actual':>9} {'Floor':>9}")
    print("-" * 60)
    for r in results:
        if r["status"] == "SKIPPED":
            print(f"{r['module']:<28} {'SKIP':<10} {'—':>9} {'—':>9}")
        elif r["status"].startswith("MISSING"):
            print(f"{r['module']:<28} {r['status']:<10} {'N/A':>9} {r['minLinePercent']:>8.1f}%")
        else:
            print(
                f"{r['module']:<28} {r['status']:<10} "
                f"{r['actualLinePercent']:>8.2f}% {r['minLinePercent']:>8.1f}%"
            )
    if not ok:
        print("\nERROR: One or more modules fell below their calibrated JaCoCo line-coverage floor.", file=sys.stderr)
        return 1
    print("\nOK: All measured reactor modules meet or exceed their calibrated JaCoCo line-coverage floors.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
