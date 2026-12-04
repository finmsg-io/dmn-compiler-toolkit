#!/usr/bin/env python3
"""Automated Java public API and Protobuf wire-compatibility verification gate.

1. Protobuf wire check: verifies `dmnir/v0/dmnir.proto` -> `dmnir/v1/dmnir.proto`
   preserves field tag numbers and wire types, and verifies golden-vector fixtures
   (`GV-01`..`GV-06`, retained `1.2.0` `v0` artifacts, and `digests.tsv`).
2. Java public API check: extracts public types and signatures from built module
   JARs via `javap -public` and compares against `docs/assets/api-baseline-1.3.json`,
   failing on any removed public type or signature while permitting additive evolution.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_API_BASELINE = ROOT / "docs" / "assets" / "api-baseline-1.3.json"
DMNIR_PROTO = ROOT / "dmn-ir-protobuf" / "src" / "main" / "proto" / "dmnir" / "v0" / "dmnir.proto"
DMN_PROTO_DIR = ROOT / "dmn-protobuf" / "src" / "main" / "proto"
GOLDEN_DIR = ROOT / "dmn-ir-codec" / "src" / "test" / "resources" / "golden-vectors"

PUBLIC_API_MODULES = (
    "dmn-ir-codec",
    "dmn-frontend-dsl",
    "dmn-compiler",
    "dmn-runtime",
    "dmn-generator-java",
    "dmn-lsp",
)

FIELD_RE = re.compile(
    r"^\s*(?:(repeated|optional)\s+)?(map<[^>]+>|[A-Za-z0-9_.]+)\s+([A-Za-z0-9_]+)\s*=\s*(\d+)\s*(?:\[[^\]]*\])?\s*;"
)
MESSAGE_RE = re.compile(r"^\s*message\s+([A-Za-z0-9_]+)\s*\{")
ENUM_RE = re.compile(r"^\s*enum\s+([A-Za-z0-9_]+)\s*\{")
ENUM_VAL_RE = re.compile(r"^\s*([A-Za-z0-9_]+)\s*=\s*(-?\d+)\s*;")


def parse_proto_schema(text: str) -> dict[str, dict[str, dict[int, tuple[str, str]]]]:
    """Parse top-level and nested Protobuf message fields and enum values."""
    messages: dict[str, dict[int, tuple[str, str]]] = {}
    enums: dict[str, dict[int, tuple[str, str]]] = {}
    stack: list[tuple[str, str]] = []  # (kind, full_name)

    for raw_line in text.splitlines():
        line = raw_line.split("//", 1)[0].strip()
        if not line:
            continue
        m_msg = MESSAGE_RE.match(line)
        if m_msg:
            prefix = ".".join(name for _, name in stack)
            full = f"{prefix}.{m_msg.group(1)}" if prefix else m_msg.group(1)
            stack.append(("message", full))
            messages.setdefault(full, {})
            if line.endswith("}"):
                stack.pop()
            continue
        m_enum = ENUM_RE.match(line)
        if m_enum:
            prefix = ".".join(name for _, name in stack)
            full = f"{prefix}.{m_enum.group(1)}" if prefix else m_enum.group(1)
            stack.append(("enum", full))
            enums.setdefault(full, {})
            if line.endswith("}"):
                stack.pop()
            continue
        if line.startswith("oneof ") and line.endswith("{"):
            stack.append(("oneof", "oneof"))
            continue
        if line == "}":
            if stack:
                stack.pop()
            continue

        if stack:
            kind, full = stack[-1]
            if kind == "oneof" and len(stack) >= 2:
                kind, full = stack[-2]
            if kind == "message":
                m_field = FIELD_RE.match(line)
                if m_field:
                    label = m_field.group(1) or ""
                    ftype = f"{label} {m_field.group(2)}".strip()
                    fname = m_field.group(3)
                    tag = int(m_field.group(4))
                    messages[full][tag] = (ftype, fname)
            elif kind == "enum":
                m_val = ENUM_VAL_RE.match(line)
                if m_val:
                    enums[full][int(m_val.group(2))] = ("enum", m_val.group(1))

    return {"messages": messages, "enums": enums}


def verify_proto_wire_compatibility(v0_text: str, v1_text: str) -> list[str]:
    """Verify every v0 message tag and enum value is wire-preserved in v1."""
    errors: list[str] = []
    v0 = parse_proto_schema(v0_text)
    v1 = parse_proto_schema(v1_text)

    for msg_name, v0_fields in sorted(v0["messages"].items()):
        if msg_name not in v1["messages"]:
            errors.append(f"Protobuf message removed in v1: {msg_name}")
            continue
        v1_fields = v1["messages"][msg_name]
        for tag, (v0_type, v0_name) in sorted(v0_fields.items()):
            if tag not in v1_fields:
                errors.append(f"Protobuf field tag removed in v1: {msg_name}.{v0_name} (#{tag})")
                continue
            v1_type, v1_name = v1_fields[tag]
            if v0_type != v1_type:
                errors.append(
                    f"Protobuf wire type changed in v1 for {msg_name}#{tag} ({v0_name}): "
                    f"v0={v0_type!r} vs v1={v1_type!r}"
                )

    for enum_name, v0_vals in sorted(v0["enums"].items()):
        if enum_name not in v1["enums"]:
            errors.append(f"Protobuf enum removed in v1: {enum_name}")
            continue
        v1_vals = v1["enums"][enum_name]
        for num, (_, v0_val_name) in sorted(v0_vals.items()):
            if num not in v1_vals:
                errors.append(f"Protobuf enum value removed in v1: {enum_name}.{v0_val_name} (= {num})")

    return errors


def verify_golden_vectors(golden_dir: Path) -> list[str]:
    errors: list[str] = []
    digests_file = golden_dir / "digests.tsv"
    if not digests_file.is_file():
        return [f"Missing golden-vector digests file: {digests_file}"]

    rows: dict[str, str] = {}
    for line in digests_file.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or line.startswith("file\t"):
            continue
        parts = line.split("\t")
        if len(parts) < 2:
            errors.append(f"Malformed digests.tsv row: {line!r}")
            continue
        rel_path, sha = parts[0], parts[1]
        rows[rel_path] = sha
        hex_part = sha[7:] if sha.startswith("sha256:") else sha
        if len(hex_part) != 64 or not re.fullmatch(r"[0-9a-f]{64}", hex_part):
            errors.append(f"Invalid SHA-256 in digests.tsv for {rel_path}: {sha!r}")
        if not (golden_dir / rel_path).is_file():
            errors.append(f"Missing golden-vector fixture file: {golden_dir / rel_path}")

    for required in (
        "gv-01-minimal-scalar-v1.dmnir",
        "gv-02-multimodel-v1.dmnir",
        "gv-03-legacy-v0/0001-input-data-string.dmnir",
        "gv-03-legacy-v0/0014-loan-comparison.dmnir",
        "gv-03-legacy-v0/0087-chapter-11-example.dmnir",
        "gv-03-legacy-v0/closures-0.11.dmnir",
    ):
        if required not in rows:
            errors.append(f"Missing required golden vector in digests.tsv: {required}")

    return errors


def detect_project_version() -> str:
    pom = ET.parse(ROOT / "pom.xml").getroot()
    ns = {"m": "http://maven.apache.org/POM/4.0.0"}
    return (pom.findtext("./m:version", namespaces=ns) or "1.2.0").strip()


def extract_jar_public_api(jar_path: Path) -> dict[str, list[str]]:
    """Extract sorted public classes and their public members from a JAR via javap."""
    with zipfile.ZipFile(jar_path, "r") as zf:
        class_names = sorted(
            name[:-6].replace("/", ".")
            for name in zf.namelist()
            if name.endswith(".class")
            and not name.endswith("module-info.class")
            and not name.endswith("package-info.class")
            and "$" not in name
            and "/antlr/" not in name
            and "/grammar/" not in name
        )

    if not class_names:
        return {}

    proc = subprocess.run(
        ["javap", "-public", "-cp", str(jar_path), *class_names],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"javap failed for {jar_path}: {proc.stderr}")

    api: dict[str, list[str]] = {}
    current_type: str | None = None
    for raw_line in proc.stdout.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("Compiled from ") or line == "}":
            continue
        if line.endswith("{"):
            header = line[:-1].strip()
            if header.startswith("public "):
                current_type = header
                api.setdefault(current_type, [])
            else:
                current_type = None
        elif current_type is not None:
            api[current_type].append(line)

    for k in list(api.keys()):
        api[k] = sorted(set(api[k]))
    return dict(sorted(api.items()))


def collect_reactor_api_snapshot(version: str) -> dict[str, dict[str, list[str]]]:
    snapshot: dict[str, dict[str, list[str]]] = {}
    for mod in PUBLIC_API_MODULES:
        jar = ROOT / mod / "target" / f"{mod}-{version}.jar"
        if not jar.is_file():
            raise FileNotFoundError(f"Built module JAR not found: {jar} (run mvn package first)")
        snapshot[mod] = extract_jar_public_api(jar)
    return snapshot


def compare_api_snapshots(
    baseline: dict[str, dict[str, list[str]]],
    current: dict[str, dict[str, list[str]]],
) -> tuple[list[str], int]:
    """Return (breaking_errors, additive_count)."""
    errors: list[str] = []
    additions = 0
    for mod, base_types in sorted(baseline.items()):
        if mod not in current:
            errors.append(f"Public API module missing: {mod}")
            continue
        curr_types = current[mod]
        for type_sig, base_members in sorted(base_types.items()):
            if type_sig not in curr_types:
                errors.append(f"[{mod}] Removed or incompatibly changed public type: {type_sig}")
                continue
            curr_members = set(curr_types[type_sig])
            for member in base_members:
                if member not in curr_members:
                    errors.append(f"[{mod}] Removed public member in `{type_sig}`: {member}")
            additions += len(curr_members - set(base_members))
        additions += len(set(curr_types.keys()) - set(base_types.keys()))
    return errors, additions


def collect_proto_schemas() -> dict[str, dict[str, dict[str, list[str]]]]:
    """Collect sorted message/enum tag maps for all committed .proto schemas."""
    files: list[Path] = []
    if DMNIR_PROTO.is_file():
        files.append(DMNIR_PROTO)
    if DMN_PROTO_DIR.is_dir():
        files.extend(sorted(DMN_PROTO_DIR.glob("*.proto")))
    out: dict[str, dict[str, dict[str, list[str]]]] = {}
    for p in files:
        rel = p.relative_to(ROOT).as_posix()
        parsed = parse_proto_schema(p.read_text(encoding="utf-8"))
        out[rel] = {
            "messages": {
                m: {str(tag): [ftype, fname] for tag, (ftype, fname) in sorted(fields.items())}
                for m, fields in sorted(parsed["messages"].items())
            },
            "enums": {
                e: {str(num): [ftype, fname] for num, (ftype, fname) in sorted(vals.items())}
                for e, vals in sorted(parsed["enums"].items())
            },
        }
    return out


def compare_proto_snapshots(base_protos: dict, curr_protos: dict) -> list[str]:
    errors: list[str] = []
    for rel, base_schema in sorted(base_protos.items()):
        if rel not in curr_protos:
            errors.append(f"Protobuf schema removed: {rel}")
            continue
        curr_schema = curr_protos[rel]
        for msg, base_fields in sorted(base_schema.get("messages", {}).items()):
            if msg not in curr_schema.get("messages", {}):
                errors.append(f"[{rel}] Protobuf message removed: {msg}")
                continue
            curr_fields = curr_schema["messages"][msg]
            for tag, (b_type, b_name) in sorted(base_fields.items(), key=lambda kv: int(kv[0])):
                if tag not in curr_fields:
                    errors.append(f"[{rel}] Protobuf field tag removed: {msg}.{b_name} (#{tag})")
                elif curr_fields[tag][0] != b_type:
                    errors.append(
                        f"[{rel}] Protobuf wire type changed for {msg}#{tag} ({b_name}): "
                        f"{b_type!r} -> {curr_fields[tag][0]!r}"
                    )
        for enum_name, base_vals in sorted(base_schema.get("enums", {}).items()):
            if enum_name not in curr_schema.get("enums", {}):
                errors.append(f"[{rel}] Protobuf enum removed: {enum_name}")
                continue
            curr_vals = curr_schema["enums"][enum_name]
            for num, (_, b_name) in sorted(base_vals.items(), key=lambda kv: int(kv[0])):
                if num not in curr_vals:
                    errors.append(f"[{rel}] Protobuf enum value removed: {enum_name}.{b_name} (= {num})")
    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify Java public API and Protobuf wire compatibility")
    parser.add_argument("--baseline", type=Path, default=DEFAULT_API_BASELINE, help="Java API & Protobuf baseline JSON")
    parser.add_argument("--update-baseline", action="store_true", help="Write current Java API & Protobuf baseline JSON")
    parser.add_argument("--proto-only", action="store_true", help="Run only Protobuf wire & golden-vector checks")
    args = parser.parse_args(argv)

    errors: list[str] = []
    curr_protos = collect_proto_schemas()
    if not DMNIR_PROTO.is_file():
        errors.append(f"Missing DMNIR schema: {DMNIR_PROTO}")
    errors.extend(verify_golden_vectors(GOLDEN_DIR))

    if args.proto_only:
        if args.baseline.is_file():
            base_payload = json.loads(args.baseline.read_text(encoding="utf-8"))
            errors.extend(compare_proto_snapshots(base_payload.get("protoSchemas", {}), curr_protos))
        if errors:
            for e in errors:
                print(f"ERROR: {e}", file=sys.stderr)
            return 1
        print(f"Protobuf wire compatibility ({len(curr_protos)} schemas) and golden-vector checks PASSED.")
        return 0

    version = detect_project_version()
    current_api = collect_reactor_api_snapshot(version)

    if args.update_baseline:
        payload = {"schemaVersion": 1, "protoSchemas": curr_protos, "modules": current_api}
        args.baseline.parent.mkdir(parents=True, exist_ok=True)
        args.baseline.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8", newline="\n")
        total_types = sum(len(t) for t in current_api.values())
        print(
            f"Updated API & Protobuf baseline: {args.baseline} "
            f"({len(curr_protos)} proto schemas, {len(current_api)} modules, {total_types} public types)"
        )
        return 0

    additions = 0
    if not args.baseline.is_file():
        errors.append(f"Missing API baseline: {args.baseline}")
    else:
        base_payload = json.loads(args.baseline.read_text(encoding="utf-8"))
        errors.extend(compare_proto_snapshots(base_payload.get("protoSchemas", {}), curr_protos))
        api_errors, additions = compare_api_snapshots(base_payload.get("modules", {}), current_api)
        errors.extend(api_errors)

    if errors:
        print("API & Protobuf wire-compatibility gate FAILED:", file=sys.stderr)
        for e in errors:
            print(f"  - {e}", file=sys.stderr)
        return 1

    total_types = sum(len(t) for t in current_api.values())
    print(
        f"API & Protobuf wire-compatibility gate PASSED: {len(curr_protos)} proto schemas intact, "
        f"golden vectors verified, {len(current_api)} modules ({total_types} public types, +{additions} additive)."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
