#!/usr/bin/env python3
"""Verify docs/reference/cli-commands.md matches the implemented DmnDslCli commands and flags.

Catches CLI documentation drift in CI without needing to boot a JVM on docs-only PRs:
1. Extracts the authoritative subcommand dispatch list from DmnDslCli.java.
2. Verifies every implemented subcommand is documented in docs/reference/cli-commands.md
   and no undocumented/phantom command appears in the summary table or examples.
3. Validates command examples (loadgen --target / --distribution, diff positional syntax,
   compile --target) against the implemented CLI contracts.
"""

from __future__ import annotations

import pathlib
import re
import sys

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
CLI_JAVA = REPO_ROOT / "dmn-compiler/src/main/java/io/finmsg/dmn/compiler/cli/DmnDslCli.java"
CLI_DOC = REPO_ROOT / "docs/reference/cli-commands.md"

ALLOWED_LOADGEN_TARGETS = {"jsonl", "kafka", "spark", "flink", "kql", "grpc"}
ALLOWED_LOADGEN_DISTRIBUTIONS = {"uniform", "boundary", "skewed"}
ALLOWED_COMPILE_TARGETS = {"dmnir", "java", "sparksql", "flinksql", "kql", "duckdb"}
FORBIDDEN_LOADGEN_FLAGS = {"--profile"}
FORBIDDEN_DIFF_FLAGS = {"--baseline", "--candidate", "--cases"}


def extract_implemented_commands(java_source: str) -> set[str]:
    """Extract subcommand names from the main switch (cmd) block in DmnDslCli.java."""
    switch_match = re.search(r"switch\s*\(\s*cmd\s*\)\s*\{(?P<body>.*?)\n\s*\};", java_source, re.S)
    if not switch_match:
        raise ValueError("Could not locate switch (cmd) dispatch table in DmnDslCli.java")
    body = switch_match.group("body")
    commands: set[str] = set()
    for line in body.splitlines():
        m = re.search(r"case\s+([^->]+)->", line)
        if not m:
            continue
        for lit in re.findall(r'"([a-z][a-z0-9-]*)"', m.group(1)):
            commands.add(lit)
    return commands


def extract_documented_table_commands(doc_text: str) -> set[str]:
    """Extract subcommands listed in the Command Summary markdown table."""
    commands: set[str] = set()
    for line in doc_text.splitlines():
        m = re.match(r"^\|\s*`([a-z][a-z0-9-]*)`\s*\|", line.strip())
        if m:
            commands.add(m.group(1))
    return commands


def extract_dmnc_invocations(doc_text: str) -> list[str]:
    """Extract logical dmnc command lines (joining backslash continuations) from fenced bash/sh blocks."""
    invocations: list[str] = []
    in_fence = False
    buf = ""
    for raw in doc_text.splitlines():
        stripped = raw.strip()
        if stripped.startswith("```"):
            if in_fence and buf:
                invocations.append(buf)
                buf = ""
            in_fence = not in_fence
            continue
        if not in_fence:
            continue
        if not stripped or stripped.startswith("#"):
            if buf:
                invocations.append(buf)
                buf = ""
            continue
        if buf:
            if stripped.endswith("\\"):
                buf += " " + stripped[:-1].strip()
            else:
                buf += " " + stripped
                invocations.append(buf)
                buf = ""
        elif stripped.startswith("dmnc "):
            if stripped.endswith("\\"):
                buf = stripped[:-1].strip()
            else:
                invocations.append(stripped)
    if buf:
        invocations.append(buf)
    return invocations


def validate_cli_docs(java_source: str, doc_text: str) -> list[str]:
    errors: list[str] = []
    implemented = extract_implemented_commands(java_source)
    documented = extract_documented_table_commands(doc_text)

    missing_from_doc = sorted(implemented - documented)
    if missing_from_doc:
        errors.append(
            f"Implemented DmnDslCli commands missing from docs/reference/cli-commands.md table: {missing_from_doc}"
        )
    unknown_in_doc = sorted(documented - implemented)
    if unknown_in_doc:
        errors.append(
            f"Documented commands in docs/reference/cli-commands.md table not implemented in DmnDslCli.java: {unknown_in_doc}"
        )

    invocations = extract_dmnc_invocations(doc_text)
    if not invocations:
        errors.append("No `dmnc ...` examples found in docs/reference/cli-commands.md")

    for inv in invocations:
        tokens = inv.split()
        if len(tokens) < 2:
            continue
        subcmd = tokens[1]
        if subcmd.startswith("-"):
            continue
        if subcmd not in implemented:
            errors.append(f"Example uses unknown dmnc subcommand `{subcmd}`: {inv}")
            continue

        if subcmd == "loadgen":
            for bad in FORBIDDEN_LOADGEN_FLAGS:
                if bad in tokens:
                    errors.append(f"loadgen example uses invalid flag `{bad}` (use `--distribution`): {inv}")
            if "--target" in tokens:
                idx = tokens.index("--target")
                if idx + 1 < len(tokens):
                    target = tokens[idx + 1].strip("'\"")
                    if target not in ALLOWED_LOADGEN_TARGETS and "|" not in target and not target.startswith("<"):
                        errors.append(
                            f"loadgen example uses unsupported --target `{target}` "
                            f"(allowed: {sorted(ALLOWED_LOADGEN_TARGETS)}): {inv}"
                        )
            if "--distribution" in tokens:
                idx = tokens.index("--distribution")
                if idx + 1 < len(tokens):
                    dist = tokens[idx + 1].strip("'\"")
                    if dist not in ALLOWED_LOADGEN_DISTRIBUTIONS and "|" not in dist and not dist.startswith("<"):
                        errors.append(
                            f"loadgen example uses unsupported --distribution `{dist}` "
                            f"(allowed: {sorted(ALLOWED_LOADGEN_DISTRIBUTIONS)}): {inv}"
                        )

        if subcmd == "diff":
            for bad in FORBIDDEN_DIFF_FLAGS:
                if bad in tokens:
                    errors.append(
                        f"diff example uses invalid flag `{bad}` (use `dmnc diff <baseline> <candidate> --dataset ...`): {inv}"
                    )

        if subcmd == "compile" and "--target" in tokens:
            idx = tokens.index("--target")
            if idx + 1 < len(tokens):
                target = tokens[idx + 1].strip("'\"")
                if target not in ALLOWED_COMPILE_TARGETS and "|" not in target and not target.startswith("<"):
                    errors.append(
                        f"compile example uses unsupported --target `{target}` "
                        f"(allowed: {sorted(ALLOWED_COMPILE_TARGETS)}): {inv}"
                    )

    return errors


def main() -> int:
    java_source = CLI_JAVA.read_text(encoding="utf-8")
    doc_text = CLI_DOC.read_text(encoding="utf-8")
    errors = validate_cli_docs(java_source, doc_text)
    if errors:
        print("CLI documentation verification FAILED:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1
    implemented = extract_implemented_commands(java_source)
    invocations = extract_dmnc_invocations(doc_text)
    print(
        f"CLI documentation verified: {len(implemented)} implemented commands match "
        f"docs/reference/cli-commands.md ({len(invocations)} example invocations checked)."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
