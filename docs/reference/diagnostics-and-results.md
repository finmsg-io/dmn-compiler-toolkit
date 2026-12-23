# Diagnostics & Result Formats

The DMN Compiler Toolkit uses structured, deterministic diagnostic and evaluation envelopes across the Java API (`DmnCompilationResult`), CLI (`dmnc --format json`), Language Server (`dmn-lsp`), and MCP Server (`17` tools).

For the normative schema specification, see [DevX Interface Contracts (v1)](../specs/decision-devx-contracts-v1.md).

---

## Compiler Phases & Diagnostic Severities

Every `DmnCompilerDiagnostic` carries a `severity`, `phase`, stable `code`, human-readable `message`, and source `origin` (URI + 1-based line/column span when available).

| Phase | Responsibility | Typical Diagnostic Codes |
| --- | --- | --- |
| `PARSING` | XML/DSL syntax, import resolution, lexical errors | `DSL_SYNTAX_ERROR`, `XML_PARSE_ERROR`, `IMPORT_NOT_FOUND`, `IMPORT_CYCLE` |
| `FEEL_PARSING` | FEEL expression & unary-test grammar | `FEEL_SYNTAX_ERROR`, `UNSUPPORTED_FEEL_SYNTAX` |
| `SEMANTIC_ANALYSIS` | Type checking, hit-policy validation, BKM/decision wiring | `UNARY_TEST_TYPE_MISMATCH`, `UNKNOWN_IDENTIFIER`, `DUPLICATE_DECLARATION`, `INVALID_HIT_POLICY` |
| `IR_LOWERING` | Runtime IR lowering & static optimization | `LOWERING_ERROR`, `CONSTANT_FOLD_WARNING` |
| `CODEGEN` / `IMPORT` | Backend preflight checks & KQL reverse-lifting | `KQL_FEATURE_PREP_SPLIT`, `KQL_NO_DECISIONS_FOUND`, `TARGET_PREFLIGHT_WARNING` |

| Severity | Meaning | Fails Compilation / Exit Code `1`? |
| --- | --- | --- |
| `ERROR` | Invalid syntax, type mismatch, unresolved symbol, or unsupported construct | Yes |
| `WARNING` | Non-fatal advisory (e.g., stateful KQL `summarize` split into `upstreamFeaturePrepKql`) | No |
| `INFO` | Informational metadata (e.g., optimization/folding notices) | No |

---

## CLI JSON Envelopes (`--format json`)

### `dmnc check` / `dmnc compile`

```json
{
  "ok": true,
  "modelName": "SanctionsTriage",
  "namespace": "urn:finmsg:examples:sanctions-triage",
  "dmnirSha256": "e3b0c44298fc1c149afbf4c8996fb924...",
  "diagnostics": []
}
```

### `dmnc eval`

```json
{
  "ok": true,
  "decisions": {
    "RiskScore": 95.25,
    "Action": "BLOCK"
  },
  "diagnostics": []
}
```

### `dmnc test`

```json
{
  "ok": true,
  "passed": 6,
  "failed": 0,
  "cases": [
    { "name": "sanctioned corridor blocks immediately", "passed": true }
  ]
}
```

### `dmnc import --from kql --verify-cpsat`

```json
{
  "ok": true,
  "modelName": "LoginTriage",
  "inputs": { "FailedLogins": "number" },
  "decisions": ["Severity"],
  "upstreamFeaturePrepKql": "SecurityEvent\n| summarize FailedLogins = count() by Account, bin(TimeGenerated, 1h)",
  "diagnostics": [
    {
      "severity": "WARNING",
      "code": "KQL_FEATURE_PREP_SPLIT",
      "line": 2,
      "message": "Operator 'summarize' is stateful/set-based and was isolated into upstreamFeaturePrepKql..."
    }
  ],
  "cpsatAudit": {
    "verifiedTables": 1,
    "complete": true,
    "overlapFree": true,
    "deadRules": 0
  }
}
```

---

## Exact FEEL Value Representation

To prevent IEEE-754 floating-point drift across JVM, Rust, WASM, SQL, KQL, and JSON boundaries:

- **Numbers:** Arbitrary-precision `BigDecimal` in JVM, fixed-precision `DECIMAL(38,10)` in Spark/Flink/DuckDB SQL, `128-bit decimal` in Microsoft KQL, and exact string/decimal encoding in `DMNIR v1.0` Protobuf.
- **Temporal values:** ISO-8601 strings (`YYYY-MM-DD`, `HH:MM:SS[±HH:MM]`, `YYYY-MM-DDTHH:MM:SS[±HH:MM|@Zone]`, `PnYnMnDTnHnMnS`).
- **Nulls:** Explicit FEEL `null` propagation (distinct from `false` or `0`), verified across all `3,439 / 3,439` OMG DMN TCK cases.

---

## Related Documentation

- [CLI Commands Reference](cli-commands.md)
- [DevX Interface Contracts (v1)](../specs/decision-devx-contracts-v1.md)
- [Portable DMNIR (v1.0)](../dmnir.md)
