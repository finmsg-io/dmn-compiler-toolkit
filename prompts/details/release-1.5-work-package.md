# Release 1.5.0 work package — Agentic MCP authoring, Decision Scenario Synthesizer, and WebAssembly via Rust

Date: 2026-12-06. Status: **active (`feature/prep-rel-v1.5`)** — `R15-00`..`R15-03` implemented and verified (`67/67` Rust tests including `wasm_abi`, `DmnScenarioSynthesizerTest` 3/3, `DmnMcpServerTest` 2/2); `R15-04a` (Flink SQL — 100% TCK compliance), `R15-04b` (`dmn-grpc-native`), `R15-05` (elaborated library & pattern-catalog examples), `R15-06` (WebAssembly usage guide & documentation actualization), and `R15-07` (hardened release gates) pending.
Accepted architecture authority: [ADR-0028](../../docs/architecture/adr/adr-0028-release-1-5-capability-and-topology-decision.md) (approved 2026-12-06), [ADR-0027](../../docs/architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md) (`DMNIR v1.0`), [ADR-0026](../../docs/architecture/adr/adr-0026-structured-portable-dmnir.md), and [ADR-0010](../../docs/architecture/adr/adr-0010-multi-backend-architecture.md).

## Execution progress (`feature/prep-rel-v1.5`)

| Slice | Status | Commit | Key verified evidence |
| --- | --- | --- | --- |
| `R15-00` | Done | `d80e02c8` | Cut `feature/prep-rel-v1.5` from `main` (`decd3303`); verified `v1.4.0` published + 3-OS `dmnc` CI green (`47660702755`: Linux `2m18s`, macOS `3m29s`, Windows `3m39s`); locked `1.5.0` scope per `ADR-0028` |
| `R15-01` | Done | `d80e02c8` | `IDEA-014` Phase 1: Bounded sandboxed MCP server (`DmnMcpServer`, `--mcp --workspace <dir> [--allow-write]`) with 6 tools (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_drg_graph`, `dmn_compile_dmnir`, `dmn_export_dmn_xml`), strict path-traversal & read-only guardrails, composable pattern catalog seed (`examples/pattern-catalog/`), MCP guide in `docs/guides/lsp-and-vscode-guide.md`, and `DmnMcpServerTest` 2/2 + `DmnLspServerTest` 4/4 green |
| `R15-02` | Done | `ac924ba4` | `IDEA-005` MVP: Decision Scenario Synthesizer (`DmnScenarioSynthesizer` in `dmn-compiler`), CLI `synthesize <file.decision> [--format text\|json]`, MCP tool `dmn_synthesize_scenarios` (7th tool), and round-trip `DmnDslTestRunner` verification (`DmnScenarioSynthesizerTest` 3/3 + `DmnMcpServerTest` 2/2) |
| `R15-03` | Done | `8e99b60a` | `IDEA-010`: WebAssembly (`--target wasm` / `wasm32-unknown-unknown`) via `dmn-generator-rust` (`src/wasm.rs`, zero-dep `pub mod wasm_abi`, `dmn_wasm_host.mjs`), `61,738`-byte release `.wasm` verified in Node.js `WebAssembly.instantiate` (`tests/wasm_abi.rs`), Rust guide & `rust-ci.yml` updated; `cargo test --locked --offline` 67/67 green |
| `R15-04a` | Done (100% Native Pure-SQL TCK) | *(pending commit)* | `IDEA-011`: New `dmn-generator-flinksql` module on Apache Flink `2.3.1` + JDK 25 (`DmnFlinkSqlGenerator`, pure-CTE batch + append-only streaming enrichment + optional lossless `FlinkSqlDecisionFunction`/`FlinkSqlModelFunction`, `DmnFlinkSqlGeneratorIntegrationTest` 3/3 + `FlinkSqlRuntimeSmokeTest` 1/1); wired into `dmn-tck-runner` (`-Ptck-flink`) with persistent shared `MiniCluster` and verified **`3,437 / 3,437` (`100.00%`)** official OMG DMN TCK in `219.9 s` (**`NATIVE 3,437 / 100.00%`** \| **`FALLBACK 0 / 0.00%`**, zero UDFs) |
| `R15-04b` | Done | `9f32cd54` | `IDEA-021` (Phase 2): `dmn-grpc-native` lightweight GraalVM Native Image gRPC sidecar (`DmnGrpcEvaluationService`, `DmnGrpcSidecarMain`, shaded `dmn-grpc-*-sidecar.jar`, `META-INF/native-image/` metadata, `build-dmn-grpc-native` job in `.github/workflows/native-cli.yml`, guide in `docs/guides/graalvm-native-guide.md`); `DmnGrpcSidecarTest` 2/2 + `DmnGrpcServiceTest` 4/4 + shaded JAR `--self-test` PASS |
| `R15-05` | Done | `8f294c66` | Expanded `examples/pattern-catalog/` with 4 new composable patterns (`iso-validation-lib`, multi-file diamond `payment-routing-and-fees`, `COLLECT SUM` `credit-risk-scoring`, `UNIQUE` `sla-escalation-matrix`), created `examples/library-usage/` (`README.md`, `JavaLibraryExample.java`, `wasm-node-example.mjs`), and verified end-to-end in `PatternCatalogAndLibraryExamplesTest` (3/3 PASS: 7 files format idempotently, 17/17 inline tests, `DMNIR v1.0` + DMN 1.6 XML parity, synthesizer round-trip) |
| `R15-06` | Done | `6a1d00fc` | Dedicated WebAssembly usage guide (`docs/guides/webassembly-guide.md`) wired into `mkdocs.yml`, `docs/index.md`, `docs/guides/rust-generator-guide.md`, and `README.md`; added accepted `ADR-0020`/`0021`/`0024`; retired `docs/dev/slices/`; actualized roadmap/capabilities/glossary/architect/arch-spec/SDD; tightened benchmark claims; `verify_documentation.py` + `86/86` Python tests + `mkdocs build --strict` PASS |
| `R15-07` | Pending (Mandatory) | — | Hardened Release `1.5.0` signoff gates & publication: prove real generated-Java GraalVM native consumer execution in CI, attach 3-OS `dmnc` binaries & VSIX to GitHub Release, build & verify final `1.5.0` VSIX, run `verify_api_and_wire_compat.py` against final `1.5.0` JARs, and confirm all workflows (including 3-OS `native-cli.yml`) green on the exact commit *before* tagging `v1.5.0` |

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
4. **Apache Flink SQL Backend — 100% TCK Compliance (`R15-04a` / `IDEA-011`):**
   - Full Apache Flink SQL backend for bounded batch and append-only streaming message enrichment, targeting **100% OMG DMN TCK compliance (`3,437 / 3,437`)** verified directly in the official TCK harness (no partial MVP).
5. **Lightweight GraalVM Native Image gRPC Sidecar (`R15-04b` / `IDEA-021` Phase 2):**
   - `dmn-grpc-native` GraalVM Native Image gRPC sidecar building on `dmn-runtime` AOT metadata and `native-cli.yml`, with real native-image compile-and-execute verification.
6. **Elaborated Library & Pattern-Catalog Examples (`R15-05`):**
   - Take time to design and ship rich, well-documented library examples covering multi-file `.decision` composition (`import`), shared types/BKMs, financial/domain decision patterns, and end-to-end consumption from Java, Rust, and WebAssembly, all backed by automated tests.
7. **WebAssembly Usage Guide & Documentation Actualization (`R15-06`):**
   - Author a dedicated **`docs/guides/webassembly-guide.md`** covering step-by-step compilation (`dmn-compiler` → `DMNIR` → `dmn-generator-rust --target wasm` → `cargo build --release --target wasm32-unknown-unknown`), Node.js, browser, edge/Cloudflare Workers, Wasmtime/WASI usage, exact-decimal JSON ABI contract, binary sizing, and troubleshooting.
   - Audit and update all user-facing and architecture docs for `1.5.0` capabilities: `README.md`, `docs/index.md`, `mkdocs.yml`, CLI/DSL reference (`synthesize`), LSP/MCP guide (`dmn_synthesize_scenarios`, pattern catalog), Rust/Wasm guide (`--target wasm`), backend matrix, and status/roadmap docs.
   - Tighten performance presentation across `README.md`, `docs/guides/performance-and-benchmarks.md`, and `docs/guides/rust-generator-guide.md` per independent `v1.4.0` assessment:
     - Frame results as **fastest among the tested configurations on the measured host/corpus** rather than universal "#1 DMN engine".
     - Explicitly distinguish **amortized per-evaluation batch/loop cost** from individual request p99 latency, linear core scaling, or proportional infrastructure savings.
     - Disclose **interface-overhead differences** (slot/typed structs vs. dynamic map-based APIs) and **JMH fork/window methodology bounds**.
     - Clearly separate **`3,437/3,437` official OMG DMN TCK coverage on the dynamic Rust API** from the **1,000-case / 10,000-case exact parity checks** on `pub mod typed` and `pub mod arrow_ffi`.
   - Verify with `python tools/verify_documentation.py` and `mkdocs build --strict` (zero broken links, zero warnings, accurate verified metrics).
8. **Hardened Release Signoff & Artifact Verification (`R15-07`):**
   - Keep `v1.4.0` tag immutable; close all `v1.4.0` release-signoff findings in `1.5.0`:
     - Add an end-to-end **generated-Java GraalVM `native-image` compile-and-execute proof** (not just metadata string checks) in CI.
     - Wire 3-OS `dmnc` native binaries (and packaged VSIX) into the GitHub Release publication workflow instead of leaving them as unattached Actions artifacts.
     - Rebuild and verify the version-matched **`dmn-decision-dsl-1.5.0.vsix`** after version bump.
     - Run `tools/verify_api_and_wire_compat.py` against the freshly built final `1.5.0` JARs (including `dmn-ir-codec-1.5.0.jar`).
     - Require all CI workflows (including 3-OS `native-cli.yml` and `rust-ci.yml`) to pass on the exact release commit **before** tagging `v1.5.0`.

## 2. Explicitly Deferred (`ADR-0028`)

- `IDEA-012` (Azure KQL), Go/C++ generators, `IDEA-018` (DMN 1.6 `kind="ONNX"`), `IDEA-002`/`IDEA-013` (OR-Tools), `IDEA-019` (Sanctions Triage), `IDEA-020` (SHACL-to-DMN), `IDEA-008` Level 2, and `IDEA-017` (retain single monorepo).
