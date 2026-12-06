# Release 1.5.0 work package — Agentic MCP authoring, Decision Scenario Synthesizer, and WebAssembly via Rust

Date: 2026-12-06. Status: **active (`feature/prep-rel-v1.5`)** — `R15-00` baseline locked (`v1.4.0` on `main` `decd3303`, 3-OS `dmnc` native CLI verified in CI run `47660702755`); starting `R15-01` (`IDEA-014` Phase 1 bounded sandboxed MCP server + composable pattern catalog seed).
Accepted architecture authority: [ADR-0028](../../docs/architecture/adr/adr-0028-release-1-5-capability-and-topology-decision.md) (approved 2026-12-06), [ADR-0027](../../docs/architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md) (`DMNIR v1.0`), [ADR-0026](../../docs/architecture/adr/adr-0026-structured-portable-dmnir.md), and [ADR-0010](../../docs/architecture/adr/adr-0010-multi-backend-architecture.md).

## Execution progress (`feature/prep-rel-v1.5`)

| Slice | Status | Commit | Key verified evidence |
| --- | --- | --- | --- |
| `R15-00` | Done | *(pending commit)* | Cut `feature/prep-rel-v1.5` from `main` (`decd3303`); verified `v1.4.0` published + 3-OS `dmnc` CI green (`47660702755`: Linux `2m18s`, macOS `3m29s`, Windows `3m39s`); locked `1.5.0` scope per `ADR-0028` |
| `R15-01` | Done | `d80e02c` | `IDEA-014` Phase 1: Bounded sandboxed MCP server (`DmnMcpServer`, `--mcp --workspace <dir> [--allow-write]`) with 6 tools (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_drg_graph`, `dmn_compile_dmnir`, `dmn_export_dmn_xml`), strict path-traversal & read-only guardrails, composable pattern catalog seed (`examples/pattern-catalog/`), MCP guide in `docs/guides/lsp-and-vscode-guide.md`, and `DmnMcpServerTest` 2/2 + `DmnLspServerTest` 4/4 green |
| `R15-02` | Done | *(pending commit)* | `IDEA-005` MVP: Decision Scenario Synthesizer (`DmnScenarioSynthesizer` in `dmn-compiler`), CLI `synthesize <file.decision> [--format text\|json]`, MCP tool `dmn_synthesize_scenarios` (7th tool), and round-trip `DmnDslTestRunner` verification (`DmnScenarioSynthesizerTest` 3/3 + `DmnMcpServerTest` 2/2) |
| `R15-03` | Pending | — | `IDEA-010`: WebAssembly (`wasm32-unknown-unknown` / WASI) target via `dmn-generator-rust` with parity tests |
| `R15-04` | Optional (Tier 2) | — | Pick 1 if capacity permits: `IDEA-011` pure-CTE Apache Flink SQL MVP **OR** `IDEA-021` Phase 2 `dmn-grpc-native` lightweight GraalVM sidecar |
| `R15-05` | Pending | — | Release `1.5.0` readiness gates, changelog, docs, and publication |

## 1. Mandatory Tier 1 Outcomes (`ADR-0028`)

1. **Bounded Sandboxed MCP Server & Pattern Catalog Seed (`R15-01` / `IDEA-014` Phase 1):**
   - Pure-Java stdio JSON-RPC 2.0 MCP server (`2024-11-05` / `2025-03-26` newline-delimited JSON-RPC over stdio) built directly on `dmn-compiler`, `DmnLspWorkspace`, `DmnLspSymbolIndex`, `DmnDslFormatter`, `DmnDslTestRunner`, and `JsonCodec` (`java -jar dmn-lsp-*-server.jar --mcp --workspace <dir>`).
   - Strict workspace-root sandboxing (canonical path containment check — rejects path traversal `..` or absolute paths escaping `--workspace`).
   - Read-only tools by default (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_drg_graph`, `dmn_list_patterns`); file-writing tools (`dmn_compile_dmnir`, `dmn_export_dmn_xml`) write strictly inside the sandboxed workspace and require explicit `--allow-write` flag.
   - Composable pattern catalog seed under `examples/pattern-catalog/` (reusable `.decision` libraries + tested models for tiered thresholds, ISO currency/IBAN validation, and date-window eligibility).
2. **Decision Scenario Synthesizer MVP (`R15-02` / `IDEA-005`):**
   - Analyzes decision tables and declared input/record constraints to synthesize minimal concrete input witnesses covering every reachable rule and boundary condition.
   - Emits runnable `.decision` `test "..."` blocks verified against `DmnDslTestRunner` and exposed via CLI and MCP (`dmn_synthesize_scenarios`).
3. **WebAssembly (`wasm32` / WASI) via `dmn-generator-rust` (`R15-03` / `IDEA-010`):**
   - Adds `--target wasm` emission to `dmn-generator-rust`, producing a zero-dependency WebAssembly module with clean JSON/typed ABI, verified via `cargo build --target wasm32-unknown-unknown` and host parity tests.

## 2. Explicitly Deferred (`ADR-0028`)

- `IDEA-012` (Azure KQL), Go/C++ generators, `IDEA-018` (DMN 1.6 `kind="ONNX"`), `IDEA-002`/`IDEA-013` (OR-Tools), `IDEA-019` (Sanctions Triage), `IDEA-020` (SHACL-to-DMN), `IDEA-008` Level 2, and `IDEA-017` (retain single monorepo).
