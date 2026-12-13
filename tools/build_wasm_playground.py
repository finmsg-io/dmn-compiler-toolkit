#!/usr/bin/env python3
"""Build Small, Medium, and Big DMN benchmark models into standalone WebAssembly (.wasm)
assets for both the standalone browser playground and the MkDocs documentation site.

Usage:
  python tools/build_wasm_playground.py
"""

from __future__ import annotations

import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BENCHMARK_MODELS_DIR = ROOT / "examples" / "benchmark-models"
RUST_CRATE_DIR = ROOT / "dmn-generator-rust"
RUST_BIN = RUST_CRATE_DIR / "target" / "release" / (
    "dmn-generator-rust.exe" if sys.platform.startswith("win") else "dmn-generator-rust"
)

OUTPUT_TARGETS = [
    ROOT / "docs" / "assets" / "wasm",
    ROOT / "examples" / "wasm-browser-playground" / "wasm",
]

MODELS = [
    {
        "id": "small-traffic-violation",
        "tier": "Small",
        "title": "Traffic Violation",
        "description": "Compact DMN 1.3 decision table mapping driver speed and speed limit to violation points.",
        "source": "examples/benchmark-models/small-traffic-violation.dmn",
        "presets": [
            {
                "name": "Within limit (50 in 50 zone)",
                "inputs": {"Speed": 50, "SpeedLimit": 50},
            },
            {
                "name": "Moderate speeding (72 in 50 zone)",
                "inputs": {"Speed": 72, "SpeedLimit": 50},
            },
            {
                "name": "Severe speeding (115 in 65 zone)",
                "inputs": {"Speed": 115, "SpeedLimit": 65},
            },
        ],
    },
    {
        "id": "medium-abigone",
        "tier": "Medium",
        "title": "Abigone (Apache KIE)",
        "description": "Medium-tier DMN 1.3 model with 10 boolean inputs and multi-layered decision tables.",
        "source": "examples/benchmark-models/medium-abigone.dmn",
        "presets": [
            {
                "name": "All false",
                "inputs": {f"input_{i}": False for i in range(1, 11)},
            },
            {
                "name": "Alternating flags",
                "inputs": {f"input_{i}": (i % 2 == 1) for i in range(1, 11)},
            },
            {
                "name": "All true",
                "inputs": {f"input_{i}": True for i in range(1, 11)},
            },
        ],
    },
    {
        "id": "big-ch11-loan-origination",
        "tier": "Big",
        "title": "OMG Ch. 11 Loan Origination",
        "description": "Full OMG DMN Chapter 11 loan origination graph with nested records, BKMs, and exact DECIMAL128 math.",
        "source": "examples/benchmark-models/big-ch11-loan-origination.dmn",
        "presets": [
            {
                "name": "Strong applicant (Approve / Accept)",
                "inputs": {
                    "Applicant data": {
                        "Age": 35,
                        "MartitalStatus": "M",
                        "EmploymentStatus": "EMPLOYED",
                        "ExistingCustomer": True,
                        "Monthly": {"Income": 10000, "Repayments": 1000, "Expenses": 2000},
                    },
                    "Bureau data": {"Bankrupt": False, "CreditScore": 740},
                    "Requested product": {
                        "ProductType": "STANDARD LOAN",
                        "Rate": 0.045,
                        "Term": 36,
                        "Amount": 50000,
                    },
                    "Supporting documents": "YES",
                },
            },
            {
                "name": "Borderline applicant (Refer)",
                "inputs": {
                    "Applicant data": {
                        "Age": 28,
                        "MartitalStatus": "S",
                        "EmploymentStatus": "EMPLOYED",
                        "ExistingCustomer": False,
                        "Monthly": {"Income": 5000, "Repayments": 1200, "Expenses": 2000},
                    },
                    "Bureau data": {"Bankrupt": False, "CreditScore": 610},
                    "Requested product": {
                        "ProductType": "STANDARD LOAN",
                        "Rate": 0.055,
                        "Term": 48,
                        "Amount": 120000,
                    },
                    "Supporting documents": "YES",
                },
            },
            {
                "name": "Bankrupt applicant (Decline)",
                "inputs": {
                    "Applicant data": {
                        "Age": 42,
                        "MartitalStatus": "S",
                        "EmploymentStatus": "EMPLOYED",
                        "ExistingCustomer": False,
                        "Monthly": {"Income": 4500, "Repayments": 1500, "Expenses": 2200},
                    },
                    "Bureau data": {"Bankrupt": True, "CreditScore": 520},
                    "Requested product": {
                        "ProductType": "STANDARD LOAN",
                        "Rate": 0.045,
                        "Term": 36,
                        "Amount": 90000,
                    },
                    "Supporting documents": "NO",
                },
            },
        ],
    },
]


def find_cli_jar() -> Path:
    jars = sorted((ROOT / "dmn-compiler" / "target").glob("dmn-compiler-*-cli.jar"))
    if not jars:
        raise FileNotFoundError(
            "Missing dmn-compiler-*-cli.jar under dmn-compiler/target/. "
            "Run `mvn -pl dmn-compiler -am package -DskipTests` first."
        )
    return jars[-1]


def find_lsp_jar() -> Path | None:
    jars = sorted((ROOT / "dmn-lsp" / "target").glob("dmn-lsp-*-server.jar"))
    return jars[-1] if jars else None


def convert_to_decision(lsp_jar: Path, rel_source: str) -> str:
    reqs = [
        {
            "jsonrpc": "2.0",
            "id": 1,
            "method": "initialize",
            "params": {
                "protocolVersion": "2025-03-26",
                "capabilities": {},
                "clientInfo": {"name": "build_wasm_playground", "version": "1.0"},
            },
        },
        {"jsonrpc": "2.0", "method": "notifications/initialized", "params": {}},
        {
            "jsonrpc": "2.0",
            "id": 2,
            "method": "tools/call",
            "params": {"name": "dmn_convert_to_decision", "arguments": {"path": rel_source}},
        },
    ]
    payload = "\n".join(json.dumps(r) for r in reqs) + "\n"
    proc = subprocess.run(
        ["java", "-jar", str(lsp_jar), "--mcp", "--workspace", str(ROOT)],
        input=payload,
        cwd=ROOT,
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"dmn-lsp --mcp failed ({proc.returncode}): {proc.stderr}")
    for line in proc.stdout.splitlines():
        if not line.strip():
            continue
        msg = json.loads(line)
        if msg.get("id") == 2:
            sc = msg.get("result", {}).get("structuredContent", {})
            if sc.get("dsl"):
                return sc["dsl"]
            if sc.get("files"):
                return sc["files"][0]["content"]
            raise RuntimeError(f"Unexpected dmn_convert_to_decision response: {msg}")
    raise RuntimeError(f"Missing dmn_convert_to_decision response. stderr={proc.stderr}")


def run(cmd: list[str], cwd: Path) -> subprocess.CompletedProcess[str]:
    proc = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, check=False)
    if proc.returncode != 0:
        raise RuntimeError(
            f"Command failed ({proc.returncode}): {' '.join(cmd)}\n"
            f"STDOUT:\n{proc.stdout}\nSTDERR:\n{proc.stderr}"
        )
    return proc


def main() -> int:
    cli_jar = find_cli_jar()
    lsp_jar = find_lsp_jar()
    print(f"Using compiler CLI JAR: {cli_jar.relative_to(ROOT)}")

    print("Building dmn-generator-rust (release, offline)...")
    run(["cargo", "build", "--release", "--offline"], RUST_CRATE_DIR)

    for target_dir in OUTPUT_TARGETS:
        target_dir.mkdir(parents=True, exist_ok=True)

    manifest_models = []
    host_mjs_copied = False

    with tempfile.TemporaryDirectory(prefix="dmn-wasm-playground-") as tmp_str:
        tmp_dir = Path(tmp_str)
        for spec in MODELS:
            model_id = spec["id"]
            dmn_path = ROOT / spec["source"]
            if not dmn_path.is_file():
                raise FileNotFoundError(f"Missing model file: {dmn_path}")

            dmnir_path = tmp_dir / f"{model_id}.dmnir"
            crate_dir = tmp_dir / f"crate-{model_id}"

            print(f"[{spec['tier']}] Compiling {spec['source']} -> DMNIR...")
            run(
                ["java", "-jar", str(cli_jar), "compile", str(dmn_path), "--out", str(dmnir_path)],
                ROOT,
            )

            print(f"[{spec['tier']}] Generating Rust WASM crate...")
            run([str(RUST_BIN), "--target", "wasm", str(dmnir_path), str(crate_dir)], ROOT)

            print(f"[{spec['tier']}] Building wasm32-unknown-unknown release binary...")
            run(
                ["cargo", "build", "--release", "--target", "wasm32-unknown-unknown", "--offline"],
                crate_dir,
            )

            wasm_src = crate_dir / "target" / "wasm32-unknown-unknown" / "release" / "generated_dmn.wasm"
            schema_src = crate_dir / "dmn_schema.json"
            host_src = crate_dir / "dmn_wasm_host.mjs"
            size_bytes = wasm_src.stat().st_size
            dmnir_bytes = dmnir_path.stat().st_size
            schema_obj = json.loads(schema_src.read_text(encoding="utf-8"))
            decision_text = convert_to_decision(lsp_jar, spec["source"]) if lsp_jar else None

            for target_dir in OUTPUT_TARGETS:
                shutil.copy2(wasm_src, target_dir / f"{model_id}.wasm")
                shutil.copy2(schema_src, target_dir / f"{model_id}.schema.json")
                shutil.copy2(dmn_path, target_dir / f"{model_id}.dmn")
                shutil.copy2(dmnir_path, target_dir / f"{model_id}.dmnir")
                if decision_text is not None:
                    (target_dir / f"{model_id}.decision").write_text(
                        decision_text, encoding="utf-8", newline="\n"
                    )
                if not host_mjs_copied:
                    shutil.copy2(host_src, target_dir / "dmn_wasm_host.mjs")

            host_mjs_copied = True

            entry = {
                "id": model_id,
                "tier": spec["tier"],
                "title": spec["title"],
                "description": spec["description"],
                "source": spec["source"],
                "wasmFile": f"{model_id}.wasm",
                "schemaFile": f"{model_id}.schema.json",
                "dmnFile": f"{model_id}.dmn",
                "dmnirFile": f"{model_id}.dmnir",
                "dmnirBytes": dmnir_bytes,
                "wasmBytes": size_bytes,
                "inputCount": len(schema_obj.get("inputs", [])),
                "decisionCount": len(schema_obj.get("decisions", [])),
                "presets": spec["presets"],
            }
            if decision_text is not None:
                entry["decisionFile"] = f"{model_id}.decision"
            manifest_models.append(entry)
            print(
                f"[{spec['tier']}] Built {model_id}.wasm: {size_bytes:,} bytes "
                f"({len(schema_obj.get('inputs', []))} inputs, {len(schema_obj.get('decisions', []))} decisions)"
            )

    manifest = {"models": manifest_models}
    manifest_text = json.dumps(manifest, indent=2) + "\n"
    for target_dir in OUTPUT_TARGETS:
        (target_dir / "manifest.json").write_text(manifest_text, encoding="utf-8", newline="\n")

    print("WASM playground assets updated successfully.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
