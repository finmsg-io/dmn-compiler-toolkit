#!/usr/bin/env python3
"""Verify full JVM-vs-native behavioral parity for standalone `dmnc` CLI (R14-04 / IDEA-021).

Checks the complete `DmnDslCli` command surface on the multi-file adoption example:
  1. `check <file> --format json`       -> identical exit code (0) & JSON result
  2. `format <file>`                    -> byte-identical formatted output
  3. `test <file> --format json`        -> identical exit code (0) & test counts
  4. `compile <file> --out <f> --format json` -> byte-identical `.dmnir` & identical SHA-256
  5. `export <file> --out <d> --dmn-version 1.6 --format json` -> byte-identical `.dmn` XMLs
  6. Negative exit codes: unknown command (exit 2) and broken `.decision` (exit 1)

Also measures actual binary size, startup latency (`--help`), and `check` latency,
and optionally generates SHA-256 / SHA-512 checksum manifests.

Usage:
    python tools/verify_dmnc_parity.py --dmnc dmn-compiler/target/dmnc
    python tools/verify_dmnc_parity.py --self-check
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import platform
import statistics
import subprocess
import sys
import tempfile
import time
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_EXAMPLE = REPO_ROOT / "examples" / "data-quality-adoption" / "payment-quality-check.decision"


def find_cli_jar(repo_root: Path) -> Path:
    target_dir = repo_root / "dmn-compiler" / "target"
    matches = sorted(target_dir.glob("dmn-compiler-*-cli.jar"))
    if not matches:
        raise FileNotFoundError(
            f"No shaded dmn-compiler-*-cli.jar found in {target_dir}. "
            "Build it with: mvn -pl dmn-compiler -am package -DskipTests"
        )
    return matches[-1]


def run_cli(cmd_prefix: list[str], args: list[str], env: dict[str, str] | None = None) -> tuple[int, bytes, bytes, float]:
    t0 = time.perf_counter()
    proc = subprocess.run(
        cmd_prefix + args,
        capture_output=True,
        env=env,
        check=False,
    )
    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    return proc.returncode, proc.stdout, proc.stderr, elapsed_ms


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    h.update(path.read_bytes())
    return h.hexdigest()


def sha512_file(path: Path) -> str:
    h = hashlib.sha512()
    h.update(path.read_bytes())
    return h.hexdigest()


def normalize_json_stdout(raw: bytes) -> dict:
    text = raw.decode("utf-8", errors="replace").strip()
    return json.loads(text)


def verify_parity(
    jvm_cmd: list[str],
    candidate_cmd: list[str],
    example_file: Path,
    candidate_env: dict[str, str] | None = None,
    candidate_binary: Path | None = None,
) -> dict:
    """Run all 6 parity checks comparing `candidate_cmd` against `jvm_cmd`."""
    if not example_file.is_file():
        raise FileNotFoundError(f"Missing example file: {example_file}")

    checks: dict[str, dict] = {}
    with tempfile.TemporaryDirectory(prefix="dmnc-parity-") as tmp:
        tmp_path = Path(tmp)

        # 1. check --format json
        j_rc, j_out, j_err, j_ms = run_cli(jvm_cmd, ["check", str(example_file), "--format", "json"])
        c_rc, c_out, c_err, c_ms = run_cli(candidate_cmd, ["check", str(example_file), "--format", "json"], candidate_env)
        assert j_rc == 0 and c_rc == 0, f"check failed: jvm={j_rc} ({j_err!r}), cand={c_rc} ({c_err!r})"
        j_json = normalize_json_stdout(j_out)
        c_json = normalize_json_stdout(c_out)
        assert j_json == c_json, f"check JSON mismatch:\nJVM:  {j_json}\nCAND: {c_json}"
        checks["check"] = {"exitCode": c_rc, "ok": True, "jvmMs": round(j_ms, 2), "candidateMs": round(c_ms, 2)}

        # 2. format (byte-identical stdout)
        j_rc, j_out, j_err, _ = run_cli(jvm_cmd, ["format", str(example_file)])
        c_rc, c_out, c_err, _ = run_cli(candidate_cmd, ["format", str(example_file)], candidate_env)
        assert j_rc == 0 and c_rc == 0, f"format failed: jvm={j_rc} ({j_err!r}), cand={c_rc} ({c_out!r} / {c_err!r})"
        assert j_out == c_out, "format stdout bytes differ between JVM CLI and candidate"
        checks["format"] = {"exitCode": c_rc, "byteIdentical": True, "bytes": len(c_out)}

        # 3. test --format json
        j_rc, j_out, j_err, _ = run_cli(jvm_cmd, ["test", str(example_file), "--format", "json"])
        c_rc, c_out, c_err, _ = run_cli(candidate_cmd, ["test", str(example_file), "--format", "json"], candidate_env)
        assert j_rc == 0 and c_rc == 0, f"test failed: jvm={j_rc} ({j_err!r}), cand={c_rc} ({c_out!r} / {c_err!r})"
        j_test = normalize_json_stdout(j_out)
        c_test = normalize_json_stdout(c_out)
        assert j_test == c_test, f"test JSON mismatch:\nJVM:  {j_test}\nCAND: {c_test}"
        checks["test"] = {"exitCode": c_rc, "passed": c_test["passed"], "total": c_test["total"]}

        # 4. compile --out <dmnir> --format json (byte-identical .dmnir + identical sha256)
        j_dmnir = tmp_path / "jvm.dmnir"
        c_dmnir = tmp_path / "cand.dmnir"
        j_rc, j_out, j_err, _ = run_cli(jvm_cmd, ["compile", str(example_file), "--out", str(j_dmnir), "--format", "json"])
        c_rc, c_out, c_err, _ = run_cli(
            candidate_cmd, ["compile", str(example_file), "--out", str(c_dmnir), "--format", "json"], candidate_env
        )
        assert j_rc == 0 and c_rc == 0, f"compile failed: jvm={j_rc} ({j_err!r}), cand={c_rc} ({c_out!r} / {c_err!r})"
        j_comp = normalize_json_stdout(j_out)
        c_comp = normalize_json_stdout(c_out)
        assert j_comp["sha256"] == c_comp["sha256"], f"SHA-256 mismatch: {j_comp['sha256']} vs {c_comp['sha256']}"
        assert j_dmnir.read_bytes() == c_dmnir.read_bytes(), "Compiled .dmnir bytes differ"
        checks["compile"] = {
            "exitCode": c_rc,
            "byteIdentical": True,
            "bytes": c_comp["bytes"],
            "sha256": c_comp["sha256"],
        }

        # 5. export --out <dir> --dmn-version 1.6 --format json (byte-identical DMN XML files)
        j_xml_dir = tmp_path / "jvm-xml"
        c_xml_dir = tmp_path / "cand-xml"
        j_rc, j_out, j_err, _ = run_cli(
            jvm_cmd, ["export", str(example_file), "--out", str(j_xml_dir), "--dmn-version", "1.6", "--format", "json"]
        )
        c_rc, c_out, c_err, _ = run_cli(
            candidate_cmd,
            ["export", str(example_file), "--out", str(c_xml_dir), "--dmn-version", "1.6", "--format", "json"],
            candidate_env,
        )
        assert j_rc == 0 and c_rc == 0, f"export failed: jvm={j_rc} ({j_err!r}), cand={c_rc} ({c_out!r} / {c_err!r})"
        j_exp = normalize_json_stdout(j_out)
        c_exp = normalize_json_stdout(c_out)
        assert j_exp["files"] == c_exp["files"], f"Exported file list mismatch: {j_exp['files']} vs {c_exp['files']}"
        for fname in c_exp["files"]:
            assert (j_xml_dir / fname).read_bytes() == (c_xml_dir / fname).read_bytes(), f"XML mismatch in {fname}"
        checks["export"] = {"exitCode": c_rc, "byteIdentical": True, "files": c_exp["files"]}

        # 6. synthesize --format json
        tiered = REPO_ROOT / "examples" / "pattern-catalog" / "tiered-fee-schedule.decision"
        j_rc, j_out, j_err, _ = run_cli(jvm_cmd, ["synthesize", str(tiered), "--format", "json"])
        c_rc, c_out, c_err, _ = run_cli(candidate_cmd, ["synthesize", str(tiered), "--format", "json"], candidate_env)
        assert j_rc == 0 and c_rc == 0, f"synthesize failed: jvm={j_rc} ({j_err!r}), cand={c_rc} ({c_err!r})"
        j_syn = normalize_json_stdout(j_out)
        c_syn = normalize_json_stdout(c_out)
        assert j_syn == c_syn, f"synthesize JSON mismatch:\nJVM:  {j_syn}\nCAND: {c_syn}"
        checks["synthesize"] = {"exitCode": c_rc, "scenarioCount": c_syn.get("scenarioCount", 0)}

        # 7. init --target kql --format json
        j_init_dir = tmp_path / "init-jvm"
        c_init_dir = tmp_path / "init-cand"
        j_rc, j_out, j_err, _ = run_cli(jvm_cmd, ["init", str(j_init_dir), "--name", "ParityApp", "--target", "kql", "--format", "json"])
        c_rc, c_out, c_err, _ = run_cli(
            candidate_cmd, ["init", str(c_init_dir), "--name", "ParityApp", "--target", "kql", "--format", "json"], candidate_env
        )
        assert j_rc == 0 and c_rc == 0, f"init failed: jvm={j_rc} ({j_err!r}), cand={c_rc} ({c_err!r})"
        j_init = normalize_json_stdout(j_out)
        c_init = normalize_json_stdout(c_out)
        assert j_init["target"] == c_init["target"] == "kql"
        assert j_init["createdFiles"] == c_init["createdFiles"], "init createdFiles mismatch"
        checks["init"] = {"exitCode": c_rc, "target": c_init["target"], "files": len(c_init["createdFiles"])}

        # 8. lint --format json
        v1_file = c_init_dir / "model" / "policy-v1.decision"
        v2_file = c_init_dir / "model" / "policy-v2.decision"
        fix_file = c_init_dir / "fixtures" / "cases.fixture.json"
        j_rc, j_out, j_err, _ = run_cli(jvm_cmd, ["lint", str(v1_file), "--format", "json"])
        c_rc, c_out, c_err, _ = run_cli(candidate_cmd, ["lint", str(v1_file), "--format", "json"], candidate_env)
        assert j_rc == c_rc, f"lint exit code mismatch: jvm={j_rc}, cand={c_rc}"
        assert normalize_json_stdout(j_out) == normalize_json_stdout(c_out), "lint JSON mismatch"
        checks["lint"] = {"exitCode": c_rc, "ok": True}

        # 9. diff --dataset <fixture> --format json
        j_rc, j_out, j_err, _ = run_cli(jvm_cmd, ["diff", str(v1_file), str(v2_file), "--dataset", str(fix_file), "--format", "json"])
        c_rc, c_out, c_err, _ = run_cli(
            candidate_cmd, ["diff", str(v1_file), str(v2_file), "--dataset", str(fix_file), "--format", "json"], candidate_env
        )
        assert j_rc == 0 and c_rc == 0, f"diff failed: jvm={j_rc} ({j_err!r}), cand={c_rc} ({c_err!r})"
        j_diff = normalize_json_stdout(j_out)
        c_diff = normalize_json_stdout(c_out)
        assert j_diff == c_diff, f"diff JSON mismatch:\nJVM:  {j_diff}\nCAND: {c_diff}"
        checks["diff"] = {"exitCode": c_rc, "totalCases": c_diff.get("totalCases"), "outputChangedCases": c_diff.get("outputChangedCases")}

        # 10. counterfactual --format json
        cf_args = [
            "counterfactual",
            str(v1_file),
            "--decision",
            "ApprovalAction",
            "--target",
            '"AUTO_APPROVE"',
            "--input",
            '{"Amount":15000,"CustomerTier":"STANDARD"}',
            "--immutable",
            "CustomerTier",
            "--format",
            "json",
        ]
        j_rc, j_out, j_err, _ = run_cli(jvm_cmd, cf_args)
        c_rc, c_out, c_err, _ = run_cli(candidate_cmd, cf_args, candidate_env)
        assert j_rc == 0 and c_rc == 0, f"counterfactual failed: jvm={j_rc} ({j_err!r}), cand={c_rc} ({c_err!r})"
        j_cf = normalize_json_stdout(j_out)
        c_cf = normalize_json_stdout(c_out)
        assert j_cf == c_cf, f"counterfactual JSON mismatch:\nJVM:  {j_cf}\nCAND: {c_cf}"
        checks["counterfactual"] = {"exitCode": c_rc, "status": c_cf.get("status")}

        # 11. Negative exit codes (dmn.outcome/1): usage error (3) and compile/parse error (2)
        j_rc3, _, _, _ = run_cli(jvm_cmd, ["nonexistent-cmd"])
        c_rc3, _, _, _ = run_cli(candidate_cmd, ["nonexistent-cmd"], candidate_env)
        assert j_rc3 == 3 and c_rc3 == 3, f"Expected exit 3 for unknown cmd, got jvm={j_rc3}, cand={c_rc3}"

        broken = tmp_path / "broken.decision"
        broken.write_text('model Broken\nnamespace "urn:broken"\ndecision D:\n', encoding="utf-8")
        j_rc2, _, _, _ = run_cli(jvm_cmd, ["check", str(broken), "--format", "json"])
        c_rc2, _, _, _ = run_cli(candidate_cmd, ["check", str(broken), "--format", "json"], candidate_env)
        assert j_rc2 == 2 and c_rc2 == 2, f"Expected exit 2 for broken model, got jvm={j_rc2}, cand={c_rc2}"
        checks["exitCodes"] = {"usageError": c_rc3, "parseError": c_rc2}

        # Startup & check latency measurement (5 runs)
        help_times = [run_cli(candidate_cmd, ["--help"], candidate_env)[3] for _ in range(5)]
        check_times = [
            run_cli(candidate_cmd, ["check", str(example_file), "--format", "json"], candidate_env)[3] for _ in range(5)
        ]

    metrics: dict[str, object] = {
        "platform": platform.platform(),
        "machine": platform.machine(),
        "helpMedianMs": round(statistics.median(help_times), 2),
        "checkMedianMs": round(statistics.median(check_times), 2),
    }
    if candidate_binary is not None and candidate_binary.is_file():
        size_bytes = candidate_binary.stat().st_size
        metrics["binaryBytes"] = size_bytes
        metrics["binaryMB"] = round(size_bytes / (1024 * 1024), 2)
        metrics["binarySha256"] = sha256_file(candidate_binary)
        metrics["binarySha512"] = sha512_file(candidate_binary)

    return {"status": "PASS", "checks": checks, "metrics": metrics}


def zero_jdk_env() -> dict[str, str]:
    """Return a copy of the environment with JAVA_HOME removed and java dirs stripped from PATH."""
    env = dict(os.environ)
    env.pop("JAVA_HOME", None)
    path_sep = os.pathsep
    filtered = []
    for entry in env.get("PATH", "").split(path_sep):
        low = entry.lower()
        if any(tok in low for tok in ("jdk", "jre", "graalvm", "java", "zulu", "temurin")):
            continue
        filtered.append(entry)
    env["PATH"] = path_sep.join(filtered)
    return env


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify JVM-vs-native parity for standalone `dmnc` CLI.")
    parser.add_argument("--dmnc", type=Path, help="Path to compiled native `dmnc` executable.")
    parser.add_argument("--cli-jar", type=Path, help="Path to dmn-compiler-*-cli.jar (auto-discovered if omitted).")
    parser.add_argument("--example", type=Path, default=DEFAULT_EXAMPLE)
    parser.add_argument("--self-check", action="store_true", help="Verify parity harness using JVM CLI against itself.")
    parser.add_argument("--zero-jdk", action="store_true", help="Strip JAVA_HOME and JDK PATH entries when running dmnc.")
    parser.add_argument("--report", type=Path, help="Optional JSON output path for parity & metrics report.")
    parser.add_argument("--checksums", type=Path, help="Optional SHA-256/SHA-512 checksum manifest output path.")
    args = parser.parse_args(argv)

    cli_jar = args.cli_jar or find_cli_jar(REPO_ROOT)
    jvm_cmd = ["java", "-jar", str(cli_jar)]

    if args.self_check:
        candidate_cmd = jvm_cmd
        candidate_env = None
        candidate_bin = None
    else:
        if not args.dmnc or not args.dmnc.is_file():
            print(f"ERROR: --dmnc binary not found: {args.dmnc}", file=sys.stderr)
            return 2
        candidate_cmd = [str(args.dmnc.resolve())]
        candidate_env = zero_jdk_env() if args.zero_jdk else None
        candidate_bin = args.dmnc.resolve()

    report = verify_parity(
        jvm_cmd=jvm_cmd,
        candidate_cmd=candidate_cmd,
        example_file=args.example.resolve(),
        candidate_env=candidate_env,
        candidate_binary=candidate_bin,
    )
    if args.report:
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    if args.checksums and candidate_bin is not None:
        args.checksums.parent.mkdir(parents=True, exist_ok=True)
        lines = [
            f"SHA256 ({candidate_bin.name}) = {report['metrics']['binarySha256']}",
            f"SHA512 ({candidate_bin.name}) = {report['metrics']['binarySha512']}",
        ]
        args.checksums.write_text("\n".join(lines) + "\n", encoding="utf-8")

    print(json.dumps(report, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
