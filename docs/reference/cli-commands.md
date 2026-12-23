# CLI Commands Reference (`dmnc`)

The standalone CLI (`dmnc` native binary or `java -jar dmn-compiler-*-cli.jar`) provides deterministic, scriptable workflows for authoring, validating, testing, importing, verifying, and compiling DMN 1.3 / 1.5 / 1.6 XML and `.decision` models.

All subcommands support human-readable output (`--format text`, default) and machine-readable JSON envelopes (`--format json`). See [Diagnostics & Result Formats](diagnostics-and-results.md) for JSON schemas and error codes.

---

## Exit Codes

| Exit Code | Meaning |
| ---: | --- |
| `0` | Command succeeded (all checks, inline tests, or format assertions passed) |
| `1` | Compilation error, semantic/FEEL diagnostic, failed inline test, `--check` drift, or I/O failure |

---

## Subcommand Summary

| Subcommand | Purpose | Key Flags |
| --- | --- | --- |
| `init` | Scaffold a turnkey project for a target backend | `--target kafka\|spark\|flink\|kql\|duckdb\|rust\|wasm`, `--out <dir>` |
| `check` | Parse, type-check, and validate DMN XML or `.decision` models | `--format text\|json` |
| `format` | Canonically format `.decision` files (comment-preserving) | `--check`, `--write` |
| `test` | Execute inline `test "..." { ... }` blocks in `.decision` models | `--format text\|json` |
| `synthesize` | Generate deterministic test scenarios from decision-table partitions | `--out <file>`, `--format text\|json` |
| `loadgen` | Generate deterministic performance & stress datasets for target platforms | `--target kafka\|spark\|flink\|kql\|duckdb\|grpc`, `--profile boundary\|skewed\|stress`, `--rows <n>`, `--seed <n>`, `--out <path>` |
| `inspect` | Inspect DRG structure, inputs, decisions, BKMs, and dependency graph | `--format text\|json` |
| `eval` | Evaluate a model against JSON input data | `--input <file\|json>`, `--decision <name>`, `--format text\|json` |
| `diff` | Replay a dataset against two model revisions and report behavioral deltas | `--baseline <model>`, `--candidate <model>`, `--cases <jsonl>`, `--format text\|json` |
| `counterfactual` | Compute minimal L0+L1 input changes to flip a decision outcome (OR-Tools CP-SAT) | `--decision <name>`, `--target <value>`, `--input <file\|json>`, `--solver cp-sat`, `--format text\|json` |
| `import` | Reverse-compile legacy Microsoft KQL rules into `.decision` DSL | `--from kql`, `--out <file>`, `--model-name <name>`, `--verify-cpsat`, `--format text\|json` |
| `compile` | Emit portable `DMNIR v1.0` or native target artifacts | `--target dmnir\|java\|sparksql\|flinksql\|kql\|duckdb`, `--mode tabular\|function`, `--out <path>` |
| `export` | Export `.decision` or DMN XML to canonical DMN 1.3 / 1.5 / 1.6 XML | `--version 1.3\|1.5\|1.6`, `--out <file>` |

---

## Common Workflows

### Validate, Format, and Run Inline Tests

```bash
dmnc check model.decision --format json
dmnc format model.decision --check
dmnc test model.decision
```

### Compile to Native Targets

```bash
# Portable DMNIR v1.0 with canonical SHA-256 digest
dmnc compile model.decision --target dmnir --out build/model.dmnir

# Zero-UDF Apache Spark SQL / Flink SQL / DuckDB SQL
dmnc compile model.decision --target sparksql --out build/spark.sql
dmnc compile model.decision --target flinksql --out build/flink.sql
dmnc compile model.decision --target duckdb --out build/duckdb.sql

# Microsoft KQL (tabular query or ADX/Fabric stored function)
dmnc compile model.decision --target kql --mode function --out build/policy.kql
```

### Import Legacy KQL & Prove Table Health in One Command

```bash
dmnc import sentinel-alert.kql --from kql --out sentinel-alert.decision --verify-cpsat --format json
```

### Generate Load-Test Datasets & Replay Policy Diffs

```bash
dmnc loadgen model.decision --target duckdb --profile boundary --rows 100000 --seed 42 --out bench/events.jsonl
dmnc diff --baseline v1/policy.decision --candidate v2/policy.decision --cases bench/events.jsonl --format json
```

### Solve Optimal Counterfactual Explanations

```bash
dmnc counterfactual credit.decision --decision Approval --target '"APPROVE"' --input rejected-case.json --solver cp-sat
```

---

## Related Documentation

- [CLI & Native Installation (GraalVM Native)](../guides/graalvm-native-guide.md)
- [Diagnostics & Result Formats](diagnostics-and-results.md)
- [Test Data & Load Generation Guide](../guides/test-data-generation-guide.md)
- [Formal Verification & Counterfactuals](../guides/ortools-formal-verification-guide.md)
