#!/usr/bin/env python3
"""Verify repository hygiene: no accidental binaries/leftovers and synced versions."""
from __future__ import annotations

import json
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
POM_NS = {"m": "http://maven.apache.org/POM/4.0.0"}

ALLOWED_BINARY_PREFIXES = (
    "docs/assets/wasm/",
    "examples/wasm-browser-playground/wasm/",
)
FORBIDDEN_EXTENSIONS = (".pdf", ".vsix", ".zip")
FORBIDDEN_EXACT_PATHS = {
    "docs/tck-dashboard.html",
    "mkdocs.yml",
    "requirements-docs.txt",
    "TCK_SPARKSQL_STATUS.md",
}
FORBIDDEN_PREFIXES = (
    "docs/javascripts/",
    "docs/stylesheets/",
    "zips/",
)


def root_pom_version(root: Path) -> str:
    pom = ET.parse(root / "pom.xml").getroot()
    ver = pom.find("m:version", POM_NS)
    if ver is None or not ver.text:
        raise ValueError("Missing <version> in root pom.xml")
    return ver.text.strip()


def tracked_files(root: Path) -> list[str]:
    out = subprocess.check_output(["git", "ls-files", "-z"], cwd=root)
    return [p.decode("utf-8", errors="replace") for p in out.split(b"\0") if p]


def check_hygiene(root: Path, files: list[str] | None = None) -> list[str]:
    errors: list[str] = []
    paths = files if files is not None else tracked_files(root)

    for rel in paths:
        norm = rel.replace("\\", "/")
        if norm in FORBIDDEN_EXACT_PATHS:
            errors.append(f"{norm}: obsolete or generated file should not be tracked in Git")
            continue
        if any(norm.startswith(prefix) for prefix in FORBIDDEN_PREFIXES):
            errors.append(f"{norm}: obsolete directory/artifact should not be tracked in Git")
            continue
        lower = norm.lower()
        if lower.endswith(FORBIDDEN_EXTENSIONS) and not any(norm.startswith(p) for p in ALLOWED_BINARY_PREFIXES):
            errors.append(
                f"{norm}: tracked binary/archive outside allowed WASM playground paths "
                f"({', '.join(ALLOWED_BINARY_PREFIXES)})"
            )

    pom_path = root / "pom.xml"
    if pom_path.is_file():
        version = root_pom_version(root)
        m = re.match(r"^(\d+\.\d+)\.", version)
        if m:
            minor_line = f"{m.group(1)}.x"
            sec_path = root / "SECURITY.md"
            if sec_path.is_file():
                sec_text = sec_path.read_text(encoding="utf-8")
                if not re.search(rf"^\|\s*{re.escape(minor_line)}\s*\|\s*:white_check_mark:", sec_text, re.MULTILINE):
                    errors.append(
                        f"SECURITY.md: active supported release line does not list '{minor_line}' "
                        f"(root pom.xml is {version})"
                    )
        docs_pkg = root / "docs-site" / "package.json"
        if docs_pkg.is_file():
            pkg_ver = json.loads(docs_pkg.read_text(encoding="utf-8")).get("version", "")
            base_version = version.removesuffix("-SNAPSHOT")
            if pkg_ver not in (version, base_version):
                errors.append(
                    f"docs-site/package.json: version {pkg_ver!r} does not match root pom.xml ({version!r})"
                )

    return errors


def main() -> int:
    errors = check_hygiene(ROOT)
    if errors:
        print("Repository hygiene verification failed:")
        print("\n".join(f"- {e}" for e in errors))
        return 1
    version = root_pom_version(ROOT)
    print(f"Repository hygiene verified (version {version}; no forbidden tracked binaries or stale policy versions).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
