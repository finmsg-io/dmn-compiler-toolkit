# Unified Decision DevX Contracts (`C0` — Release 1.6.0)

Status: **Ratified (`R16-12`)**

This specification freezes the shared contracts used by `dmnc` (CLI), `dmn-lsp` (VS Code LSP + MCP), and starter workspaces.

## 1. Shared Fixture Contract (`fixture/v1`)

Machine-readable JSON Schema: [`docs/assets/fixture-v1.schema.json`](../assets/fixture-v1.schema.json)

### 1.1 Envelope structure

```json
{
  "schemaVersion": "fixture/v1",
  "description": "Payment release regression suite",
  "model": "payment-release-v1.decision",
  "cases": [
    {
      "id": "case-01-standard-small",
      "inputs": {
        "Payment": { "Amount": 1000, "Currency": "EUR" }
      },
      "expected": {
        "ReleaseAction": "AUTO_RELEASE"
      },
      "provenance": {
        "source": "reviewed",
        "reviewedBy": "policy-owner",
        "rationale": "Baseline SEPA auto-release threshold"
      }
    }
  ]
}
```

### 1.2 Validation rules (CLI and MCP parity)

Every client uses the shared `DmnFixtureLoader`:

- `cases` must be a non-empty JSON array.
- Every case must be a JSON object with:
  - a non-blank string `id`, unique within the file;
  - a required JSON object `inputs` — **missing or non-object `inputs` is always rejected** with `file`, `recordIndex`, and `fieldPath` (never silently defaulted to `{}`).
- `decisions` (if present) must be an array of non-blank strings.
- `expected` (if present) must be a JSON object mapping decision names to expected FEEL values.
- `expectedError` (if present) must be a non-blank string.
- `tags` (if present) must be an array of non-blank strings.

### 1.3 Migration and deprecation rules

- **Legacy bare-array compatibility:** A top-level JSON array `[{ "id": "...", "inputs": { ... } }]` (as used by `examples/adoption-walkthrough/dataset.json`) is accepted during the `1.x` release line as deprecated shorthand for `fixture/v1`. It is subject to the **exact same strict per-record validation** (required `id` and required JSON-object `inputs`).
- **Forward compatibility:** Unknown `schemaVersion` values are rejected immediately with exit code `3` (`MALFORMED_FIXTURE_OR_USAGE`) and a clear upgrade message. Breaking changes require `fixture/v2` with a dual-read migration window of at least one minor release.

## 2. Exact-Value Codec (`DmnValueCodec`)

Golden vectors: [`docs/assets/exact-value-codec-vectors-v1.json`](../assets/exact-value-codec-vectors-v1.json)

- **Exact decimals:** JSON numbers are parsed directly into `java.math.BigDecimal` and serialized via `BigDecimal#toPlainString()` (never through `double` / IEEE-754 binary64). Clients running in JavaScript may also pass `{"$dmnType": "decimal", "value": "..."}` to avoid `JSON.parse` float truncation.
- **Explicit `null` vs. missing:** A key mapped to `null` is preserved as an explicit `null` entry in the input `Map`, distinct from an absent key.
- **Nested structures:** Lists and contexts are decoded and encoded recursively, preserving element order and `null` elements.
- **Temporals:** Tagged objects decode to `java.time` FEEL types and encode back losslessly:
  - `{"$dmnType": "date", "value": "YYYY-MM-DD"}` -> `LocalDate`
  - `{"$dmnType": "time", "value": "HH:MM:SS[Z|±HH:MM]"}` -> `OffsetTime` / `LocalTime`
  - `{"$dmnType": "dateTime", "value": "YYYY-MM-DDTHH:MM:SS[Z|±HH:MM]"}` -> `OffsetDateTime` / `ZonedDateTime` / `LocalDateTime`
  - `{"$dmnType": "duration", "value": "P..."}` -> `Period` (years/months) or `Duration` (days/time)

## 3. `dmn.outcome/1` Status Codes & CLI Exit Codes

Both CLI JSON output (`outcome` + `exitCode`) and MCP tool payloads share the `dmn.outcome/1` status taxonomy:

| Exit code | `dmn.outcome/1` code | Meaning |
| --- | --- | --- |
| `0` | `OK` | Command / check / evaluation / test suite succeeded |
| `1` | `REGRESSION_OR_TEST_FAILURE` | Inline test failure, format `--check` mismatch, policy diff error cases, or runtime evaluation error |
| `2` | `COMPILE_ERROR` | DSL parse error, DMN XML load error, FEEL parse error, or semantic/compiler diagnostic error |
| `3` | `MALFORMED_FIXTURE_OR_USAGE` | Malformed JSON/fixture record (with file/record/field path) or invalid CLI arguments/usage |
| `4` | `TARGET_UNSUPPORTED` | Requested target or backend capability is unsupported for the model |

On non-zero CLI exits, text and JSON outputs include a copyable `--next-step` reproduction/remediation hint when applicable.

## 4. Codex MCP Host Discovery Protocol

`dmn-lsp --mcp --workspace <dir>` exposes standard MCP stdio JSON-RPC 2.0 (`2025-03-26` and `2024-11-05`) with 12 read-only-by-default tools (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_evaluate`, `dmn_diff_policy`, `dmn_drg_graph`, `dmn_compile_dmnir`, `dmn_export_dmn_xml`, `dmn_synthesize_scenarios`, `dmn_convert_to_decision`, `dmn_list_models`, `dmn_workbench`).

Host discovery acceptance requires:
1. `initialize` handshake returning `protocolVersion`, `serverInfo`, and `capabilities.tools`.
2. `tools/list` enumerating all 12 tools with valid JSON Schema `inputSchema`.
3. Plain-MCP execution of `dmn_check` -> `dmn_evaluate` (with `trace: true`) -> `dmn_diff_policy` (with `fixture/v1` or legacy dataset) -> error recovery on malformed fixture.
4. Non-blocking fallback: if a pinned Codex host binary is unavailable in the local environment, plain-MCP stdio smoke verification + Codex setup documentation satisfy the `R16-15` gate without blocking Release 1.6.0.
