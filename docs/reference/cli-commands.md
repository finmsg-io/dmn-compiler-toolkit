# CLI Commands Reference (`dmnc`)

The standalone CLI (`dmnc` native binary or `java -jar dmn-compiler-*-cli.jar`) provides deterministic commands for authoring, validating, testing, importing, verifying, and compiling DMN 1.3 / 1.5 / 1.6 XML and `.decision` models.

All subcommands support human-readable output (`--format text`, default) and machine-readable JSON (`--format json`). `diff` also supports `--format pr-md`. See [Diagnostics & Result Formats](diagnostics-and-results.md) for envelope schemas.

---

## Global Options

| Option | Purpose |
| --- | --- |
| `--format text\|json\|pr-md` | Output format (`pr-md` is supported by `diff`; default: `text`) |
| `-I`, `--import-path <dir>` | Override base directory for multi-file model imports |
| `-V`, `--version` | Print CLI version (`1.7.0`) |
| `-h`, `--help` | Show CLI usage |

---

## Exit Codes (`dmn.outcome/1`)

| Exit Code | Outcome | Meaning |
| ---: | --- | --- |
| `0` | `OK` | Command succeeded (all checks, inline tests, or format assertions passed) |
| `1` | `REGRESSION_OR_TEST_FAILURE` | Inline test failure, lint finding, `--check` drift, policy diff regression, or runtime failure |
| `2` | `COMPILE_ERROR` | Parse, FEEL, semantic analysis, or compilation error |
| `3` | `MALFORMED_FIXTURE_OR_USAGE` | Invalid CLI arguments or malformed JSON fixture/dataset |
| `4` | `TARGET_UNSUPPORTED` | Target backend does not support a construct in the model |

---

## Subcommand Summary (18 Commands)

| Subcommand | Exact Usage | Purpose |
| --- | --- | --- |
| `init` | `dmnc init <dir> [--name <project>] [--target dmnir\|kafka\|spark\|flink\|kql\|duckdb\|rust\|wasm]` | Scaffold a project layout for a target runtime |
| `doctor` | `dmnc doctor [--format text\|json]` | Check local toolchain readiness (JDK, Cargo, optional plugins) |
| `check` | `dmnc check <file> [--strict] [-I <dir>]` | Parse, type-check, and compile DMN XML or `.decision` models |
| `format` | `dmnc format <file.decision> [--write\|--check]` | Canonically format `.decision` files (comment-preserving) |
| `lint` | `dmnc lint <file.decision>` | Report proven and heuristic decision-table/model lint findings |
| `test` | `dmnc test <file.decision> [--affected <dec1,dec2>] [-I <dir>]` | Execute inline `test "..." { ... }` blocks (optionally filtered by affected decisions) |
| `watch` | `dmnc watch <file.decision> [--once]` | Re-run `check` and `test` whenever a `.decision` file changes |
| `synthesize` | `dmnc synthesize <file.decision>` | Synthesize minimal witness test scenarios from decision tables |
| `loadgen` | `dmnc loadgen <file> --target kafka\|spark\|flink\|kql\|grpc\|jsonl --out <file> [--rows N] [--seed S] [--distribution boundary\|uniform\|skewed]` | Generate deterministic performance/stress datasets |
| `sanitize` | `dmnc sanitize <payload.json> [--model <file>] [--case-id <id>] [--out <fixture.json>]` | Sanitize a production payload into a reproducible `fixture/v1` case |
| `inspect` | `dmnc inspect <file.decision\|file.dmn\|file.dmnir>` | Inspect DRG schema, inputs, decisions, or `.dmnir` SHA-256 metadata |
| `eval` | `dmnc eval <file> --input <json\|@file> [--trace]` | Evaluate a model against JSON input (with optional rule/dependency trace) |
| `diff` | `dmnc diff <baseline> <candidate> --dataset <dataset.json> [--format text\|json\|pr-md] [--evidence <file>] [--bundle-out <file>] [--fail-on-output-change] [--fail-on-trace-change]` | Replay a dataset against two model revisions and report behavioral deltas |
| `counterfactual` | `dmnc counterfactual <file> --decision <name> --target <json-value> --input <json\|@file> [--immutable <f1,f2>] [--budget <n>] [--solver heuristic\|cp-sat]` | Compute minimal input changes to reach a desired decision outcome |
| `import` | `dmnc import <file.kql> --from kql [--model <Name>] [--out <file.decision>] [--verify-cpsat]` | Reverse-compile stateless Microsoft KQL rules into `.decision` DSL |
| `compile` | `dmnc compile <file> --out <output> [--target dmnir\|kql\|duckdb\|sparksql\|flinksql]` | Emit portable `DMNIR v1.0` or SPI-provided target artifacts |
| `build` | `dmnc build [--profile <dmn-build.json>]` | Execute a declarative `dmn-build.json` build profile |
| `export` | `dmnc export <file.dmnir\|file.decision> --out <outDir> [--dmn-version 1.6\|1.5\|1.3]` | Export canonical DMN 1.3 / 1.5 / 1.6 XML |

---

## Verified Examples

### Validate, Format, Lint, and Test

```bash
dmnc check model.decision --strict --format json
dmnc format model.decision --check
dmnc lint model.decision
dmnc test model.decision
```

### Compile Portable DMNIR and Native Targets

```bash
# Portable DMNIR v1.0 with canonical SHA-256 digest
dmnc compile model.decision --target dmnir --out build/model.dmnir

# Microsoft KQL (requires dmn-generator-kql on classpath)
dmnc compile model.decision --target kql --out build/policy.kql

# DuckDB SQL (requires dmn-generator-duckdb on classpath)
dmnc compile model.decision --target duckdb --out build/policy.sql
```

### Import Legacy KQL & Audit Table Health

```bash
dmnc import sentinel-alert.kql --from kql --model SentinelAlert --out sentinel-alert.decision --verify-cpsat --format json
```

### Generate Datasets & Replay Policy Diffs

```bash
dmnc loadgen model.decision --target jsonl --distribution boundary --rows 10000 --seed 42 --out bench/events.jsonl
dmnc diff v1/policy.decision v2/policy.decision --dataset bench/dataset.json --format pr-md --fail-on-output-change
```

### Solve Optimal Counterfactual Explanations

```bash
dmnc counterfactual credit.decision --decision Approval --target '"APPROVE"' --input @rejected-case.json --solver cp-sat
```

---

## Related Documentation

- [CLI & Native Installation (GraalVM Native)](../guides/graalvm-native-guide.md)
- [Diagnostics & Result Formats](diagnostics-and-results.md)
- [Test Data & Load Generation Guide](../guides/test-data-generation-guide.md)
- [Table Verification & Counterfactuals](../guides/ortools-formal-verification-guide.md)
