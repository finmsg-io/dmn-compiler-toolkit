#!/usr/bin/env python3
"""Verify Release 1.3.0 end-to-end Data Quality adoption example across Java and Rust.

Exercises:
  1. `DmnDslCli --format json test` on `examples/data-quality-adoption/payment-quality-check.decision`
  2. `DmnDslCli --format json compile --dmnir` producing DMNIR v1.0 + Java canonical SHA-256
  3. `dmn-generator-rust --sha256` verifying bit-for-bit identical canonical SHA-256 in Rust
  4. `dmn-generator-rust` code generation + standalone zero-JVM Rust execution across all 3 scenarios
  5. Records reproducible step timings.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
EXAMPLE_DIR = ROOT / "examples" / "data-quality-adoption"
MODEL_FILE = EXAMPLE_DIR / "payment-quality-check.decision"
RUST_CRATE_DIR = ROOT / "dmn-generator-rust"


def detect_version() -> str:
    pom = ET.parse(ROOT / "pom.xml").getroot()
    ns = {"m": "http://maven.apache.org/POM/4.0.0"}
    return (pom.findtext("./m:version", namespaces=ns) or "1.2.0").strip()


def run_step(cmd: list[str], cwd: Path) -> tuple[subprocess.CompletedProcess[str], float]:
    t0 = time.perf_counter()
    proc = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, check=False)
    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    return proc, elapsed_ms


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify end-to-end Data Quality adoption example (Java + Rust)")
    parser.add_argument("--offline", action="store_true", help="Pass --offline to cargo")
    args = parser.parse_args(argv)

    version = detect_version()
    cli_jar = ROOT / "dmn-compiler" / "target" / f"dmn-compiler-{version}-cli.jar"
    if not cli_jar.is_file():
        print(f"Missing CLI JAR: {cli_jar} (run mvn -pl dmn-compiler package first)", file=sys.stderr)
        return 1

    tmp_dir = Path(tempfile.mkdtemp(prefix="dmn-dq-adoption-"))
    try:
        # 1. Run inline DSL tests via CLI (--format json)
        test_proc, test_ms = run_step(
            ["java", "-jar", str(cli_jar), "--format", "json", "test", str(MODEL_FILE)], ROOT
        )
        if test_proc.returncode != 0:
            print(f"CLI inline tests failed:\n{test_proc.stdout}\n{test_proc.stderr}", file=sys.stderr)
            return 1
        test_json = json.loads(test_proc.stdout)
        if not test_json.get("ok"):
            print(f"CLI inline tests reported failure: {test_json}", file=sys.stderr)
            return 1

        # 2. Compile to DMNIR v1.0 via CLI (--format json) and capture Java canonical SHA-256
        dmnir_path = tmp_dir / "payment-quality-check.dmnir"
        comp_proc, comp_ms = run_step(
            ["java", "-jar", str(cli_jar), "--format", "json", "compile", str(MODEL_FILE), "--out", str(dmnir_path)],
            ROOT,
        )
        if comp_proc.returncode != 0 or not dmnir_path.is_file():
            print(f"CLI DMNIR compile failed:\n{comp_proc.stdout}\n{comp_proc.stderr}", file=sys.stderr)
            return 1
        comp_json = json.loads(comp_proc.stdout)
        java_sha = comp_json.get("sha256", "")
        if not java_sha.startswith("sha256:") or len(java_sha) != 71:
            print(f"Unexpected Java SHA-256: {comp_json}", file=sys.stderr)
            return 1

        # 3. Verify identical canonical SHA-256 in Rust and generate Rust source
        rust_bin = RUST_CRATE_DIR / "target" / "release" / ("dmn-generator-rust.exe" if sys.platform.startswith("win") else "dmn-generator-rust")
        if not rust_bin.is_file():
            build_cmd = ["cargo", "build", "--release"]
            if args.offline:
                build_cmd.append("--offline")
            bproc, _ = run_step(build_cmd, RUST_CRATE_DIR)
            if bproc.returncode != 0:
                print(f"Failed to build dmn-generator-rust:\n{bproc.stdout}\n{bproc.stderr}", file=sys.stderr)
                return 1

        sha_proc, rust_sha_ms = run_step([str(rust_bin), "--sha256", str(dmnir_path)], ROOT)
        if sha_proc.returncode != 0:
            print(f"Rust --sha256 failed:\n{sha_proc.stdout}\n{sha_proc.stderr}", file=sys.stderr)
            return 1
        rust_sha = sha_proc.stdout.strip()
        if rust_sha != java_sha:
            print(f"SHA-256 mismatch! Java={java_sha} vs Rust={rust_sha}", file=sys.stderr)
            return 1

        # 4. Generate standalone Rust crate and execute all 3 scenarios with zero JVM
        crate_dir = tmp_dir / "generated-dmn"
        gen_proc, rust_gen_ms = run_step([str(rust_bin), str(dmnir_path), str(crate_dir)], ROOT)
        if gen_proc.returncode != 0 or not (crate_dir / "lib.rs").is_file():
            print(f"Rust codegen failed:\n{gen_proc.stdout}\n{gen_proc.stderr}", file=sys.stderr)
            return 1

        (crate_dir / "examples").mkdir(parents=True, exist_ok=True)
        (crate_dir / "examples" / "verify.rs").write_text(
            """use generated_dmn::{evaluate, Value};
use std::collections::BTreeMap;

const NS: &str = "urn:finmsg:examples:payment-quality";

fn run_case(label: &str, reference: &str, currency: &str, amount: &str, iban: &str, exp_score: &str, exp_rel: &str) {
    let mut rec = BTreeMap::new();
    rec.insert("Reference".to_string(), Value::Text(reference.to_string()));
    rec.insert("Currency".to_string(), Value::Text(currency.to_string()));
    rec.insert("Amount".to_string(), Value::Number { coefficient: amount.to_string(), scale: 0 });
    rec.insert("DebtorIban".to_string(), Value::Text(iban.to_string()));

    let mut inputs = BTreeMap::new();
    inputs.insert((NS, "input_Payment"), Value::Record(rec));

    let out = evaluate(&inputs).expect("evaluation must succeed");
    let score = out.get(&(NS, "decision_QualityScore")).expect("QualityScore");
    let rel = out.get(&(NS, "decision_ReleaseDecision")).expect("ReleaseDecision");
    assert_eq!(score, &Value::Number { coefficient: exp_score.to_string(), scale: 0 }, "{label}: score mismatch");
    assert_eq!(rel, &Value::Text(exp_rel.to_string()), "{label}: release decision mismatch");
    println!("RUST_CASE_OK {label} score={exp_score} release={exp_rel}");
}

fn main() {
    let t0 = std::time::Instant::now();
    run_case("clean_sepa", "PAY-2026-0001", "EUR", "2500", "DE89370400440532013000", "100", "AUTO_RELEASE");
    run_case("high_value", "PAY-2026-0002", "USD", "250000", "GB82WEST12345698765432", "100", "MANUAL_REVIEW");
    run_case("invalid_fields", "PAY-2026-0003", "XXX", "500", "SHORT", "50", "REJECT");
    println!("RUST_EVAL_US={}", t0.elapsed().as_micros());
}
""",
            encoding="utf-8",
            newline="\n",
        )

        cargo_cmd = ["cargo", "run", "--release", "--example", "verify"]
        if args.offline:
            cargo_cmd.append("--offline")
        exec_proc, rust_build_run_ms = run_step(cargo_cmd, crate_dir)
        if exec_proc.returncode != 0 or "RUST_EVAL_US=" not in exec_proc.stdout:
            print(f"Rust execution failed:\n{exec_proc.stdout}\n{exec_proc.stderr}", file=sys.stderr)
            return 1

        print(f"JAVA_CLI_TEST_MS={test_ms:.1f}")
        print(f"JAVA_DMNIR_COMPILE_MS={comp_ms:.1f} bytes={dmnir_path.stat().st_size}")
        print(f"CANONICAL_SHA256={java_sha} (Java == Rust verified in {rust_sha_ms:.1f} ms)")
        print(f"RUST_CODEGEN_MS={rust_gen_ms:.1f}")
        print(exec_proc.stdout.strip())
        print(f"RUST_BUILD_AND_RUN_MS={rust_build_run_ms:.1f}")
        print("ADOPTION_EXAMPLE_PARITY_OK")
        return 0
    finally:
        shutil.rmtree(tmp_dir, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
