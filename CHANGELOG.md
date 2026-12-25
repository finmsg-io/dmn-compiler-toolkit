# Changelog

All notable changes to this project will be documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).
This project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [Unreleased]

### Fixed

- Flink SQL now emits bounded literal-list `for` loops as ordered arrays, preserving source order, duplicates, and null results without relying on unordered parallel `ARRAY_AGG`. PR and main CI now run the same explicit Flink SQL, Kafka Streams, KQL, and DuckDB TCK gates as release verification.

### Fixed

- **DuckDB `distinct values` ordering:** the first `v1.7.0` Linux release run reached `3,438 / 3,439` live `jdbc:duckdb:` TCK parity because `LIST_DISTINCT` does not guarantee element order. `distinct values` now keeps first-occurrence order and a single `null` at its first position, matching the Java runtime (`DmnDuckDbGeneratorTest.distinctValuesPreservesFirstOccurrenceOrderAndNulls`). `3,439 / 3,439` was reproduced locally with the fix; Linux CI confirmation is pending. The `union` built-in uses the same first-position idiom and still drops `null` (not covered by the TCK).

## [1.7.0] — 2026-12-22

### Added

- **Microsoft KQL Pure Backend (`KQL-01`–`KQL-04`, `dmn-generator-kql`, [ADR-0029](docs/architecture/adr/adr-0029-microsoft-kql-backend.md)):**
  - Added zero-Azure-SDK `io.finmsg.dmn:dmn-generator-kql` lowering Runtime IR into native Kusto tabular pipelines (`AllDecisions.kql`) and deployable `.create-or-alter function` DDL (`CreateFunction.kql`) for Azure Data Explorer (ADX), Microsoft Fabric Real-Time Intelligence, and Microsoft Sentinel.
  - Preserves exact 128-bit `decimal(...)` arithmetic, FEEL three-valued null logic, balanced $O(\log N)$ RangeTree lowering, vectorized `in (...)` / `!in (...)` hash-set probes, and compile-time constant folding (`KqlConstantFolder`, `KqlNativeCodec`).
  - Verified at **`3,439 / 3,439` (`100.00%`, `0` fallback)** native pure KQL lowering (`-Ptck,tck-kql` / `KqlTckExecutionTest`), live Docker Kustainer execution parity vs. `DmnRuntime` (`DmnKqlKustainerParityTest`), CI-verified Microsoft Sentinel example (`KqlSentinelExampleTest`), and [Microsoft KQL Developer Guide](docs/guides/kql-developer-guide.md).
- **KQL-to-DMN Reverse Compiler & Rule Auditor (`IDEA-029`):**
  - Added `DmnKqlImporter`, CLI `dmnc import <file.kql> --from kql [--verify-cpsat] [--out <file.decision>]`, and MCP tool `dmn_import_kql` lifting stateless KQL `let` scalar constants, `let` helper functions (`bkm` + `uses`), `datatable`, `extend`, `where`, `case(...)`, nested `iff(...)`, `in`/`!in`, and `between` rules into compiling `.decision` DSL while isolating stateful `summarize`/`join`/`make-series` operators into `upstreamFeaturePrepKql` with explicit `KQL_FEATURE_PREP_SPLIT` diagnostics.
  - Verified against a 15-rule Microsoft Sentinel / ADX detection corpus (`DmnKqlImporterTest`) and bi-directional KQL round-trip equivalence (`DmnKqlRoundTripKustainerTest`: structural + `DmnRuntime` parity and live Docker Kustainer equivalence).
- **Native DuckDB SQL Backend (`IDEA-023`, `dmn-generator-duckdb`):**
  - Added zero-UDF, zero-compile-time-DuckDB-dependency `io.finmsg.dmn:dmn-generator-duckdb` (`DmnDuckDbGenerator`, `DuckDbExpressionEmitter`, `DuckDbConstantFolder`, `DuckDbNativeCodec`, `DuckDbTargetArtifactProvider`) emitting topologically chained CTEs (`AllDecisions.sql`) and `CREATE OR REPLACE VIEW` DDL (`DecisionsView.sql`) with `SqlRangeTreeOptimizer` binary trees and `dmnc compile --target duckdb`.
  - Verified at **`3,439 / 3,439` (`100.00%`, `0` fallback)** native pure DuckDB SQL lowering and **`3,439 / 3,439` (`100.00%`, `0` skipped)** live embedded `jdbc:duckdb:` execution parity across all CL2/CL3 decisions, invocable BKMs, and error-result cases (`-Ptck,tck-duckdb` / `DuckDbTckExecutionTest`), plus live `read_json_auto` 10,000-row JSONL replay (`DmnDuckDbGeneratorTest`) and [DuckDB SQL Developer Guide](docs/guides/duckdb-sql-developer-guide.md).
- **Optional Google OR-Tools CP-SAT Formal Verifier & Optimizer (`OR-01`–`OR-03`, `dmn-verifier-ortools`, [ADR-0030](docs/architecture/adr/adr-0030-ortools-cpsat-formal-verifier.md)):**
  - Added zero-runtime-bloat `io.finmsg.dmn:dmn-verifier-ortools` (`ServiceLoader` SPIs: `DmnTableHealthVerifierProvider`, `DmnCounterfactualSolverProvider`, `DmnThresholdCalibratorProvider`).
  - Delivers mathematical decision-table completeness/overlap/dead-rule proofs with runtime-verified counterexamples (`dmn_prove_table_health`, VS Code `✓ Prove Table Health` CodeLens), minimal counterfactual explanations (`dmnc counterfactual --solver cp-sat`, `dmn_counterfactual`), 100%-coverage DRG witness synthesis, dynamic fraud threshold calibration (`dmn_calibrate_thresholds`), and [Table Verification & Counterfactuals Guide](docs/guides/ortools-formal-verification-guide.md).
- **Spark SQL & Flink SQL Performance Tuning (`SQL-OPT-01`–`SQL-OPT-03`):**
  - Added shared CTE Common Subexpression Elimination (CSE), 64 KB Janino Whole-Stage CodeGen stage splitting, bounded `DECIMAL(18,s)` / `BIGINT` narrowing, and shared `SqlRangeTreeOptimizer` balanced binary range-tree lowering across Spark SQL, Flink SQL, KQL, and DuckDB SQL.
- **Deterministic Multi-Target Load Generator & Flagship Banking Showcase (`DEVX-17`, `IDEA-019`):**
  - Added `DmnLoadGenerator` (`dmnc loadgen --target kafka|spark|flink|kql|jsonl|grpc --distribution boundary|uniform|skewed --seed <S>`) and [Test Data & Load Generation Guide](docs/guides/test-data-generation-guide.md).
  - Added live side-by-side KQL / Spark SQL / Flink SQL / DuckDB SQL preview (`dmn/previewTarget`, `dmn_preview_target`, VS Code `dmn.previewTargetCode`, MCP Workbench preview tab) and `dmnc init --target kafka|spark|flink|kql|rust|wasm`.
  - Added turnkey ISO 20022 `pacs.008` Real-Time Payment Sanctions Screening & Compliance Triage showcase (`examples/sanctions-triage/`, verified in CI by `SanctionsTriageShowcaseTest`).
- **Astro Starlight Information Architecture, Print-to-PDF & Continuous Hygiene (`DOC-UX-02`, `DOC-UX-03`):**
  - Retired MkDocs; standardized CI on Astro Starlight (`docs-site/`, upgraded to Astro `5.15.9` + Starlight `0.37.6`) with a 7-group task-based navigation, [Choose Your Path](docs/choose-your-path.md), [Standards & External Resources](docs/standards-and-resources.md), standalone reference pages ([CLI Commands](docs/reference/cli-commands.md), [Diagnostics & Result Formats](docs/reference/diagnostics-and-results.md), [Deployment & Security](docs/reference/deployment-and-security.md)), consolidated header **Print / PDF** menu (single page + full `/print-all/` handbook), live `tck-dashboard.html` GitHub Pages publishing, `tools/verify_repo_hygiene.py`, and weekly OMG TCK upstream monitor (`.github/workflows/tck-upstream-watch.yml`).

### Changed

- **All Capabilities Graduated to `Established (1.7.0)` (`GRAD-01`–`GRAD-03`):**
  - **WebAssembly (`wasm32`):** Frozen `wasm_abi` v1 contract (`dmn_abi_version() == 1`) verified across 11 compiled `.wasm` models in mandatory Node.js CI (`rust-ci.yml`).
  - **Bounded MCP Server & DMN Workbench:** Expanded to **17** workspace-sandboxed tools (adding `dmn_prove_table_health`, `dmn_calibrate_thresholds`, `dmn_preview_target`, `dmn_counterfactual`, `dmn_import_kql`), locked by `DmnMcpGoldenContractTest` + Playwright Chromium E2E (`workbench.spec.mjs`), and upgraded Workbench UI with **What-If / Counterfactual**, **Import KQL**, and **DuckDB SQL** preview.
  - **GraalVM Native `dmnc` CLI:** 11-command zero-JDK parity verified across Linux/macOS/Windows (`verify_dmnc_parity.py`) with SHA-256-checksummed 3-OS release archives attached in `publish-release.yml`.
- **11-Backend TCK Conformance Evidence:** **10** backends pass `3,439 / 3,439` (`100.00%`) live execution (`34,390 / 34,390` outcomes, including **DuckDB SQL** live on embedded `jdbc:duckdb:`); **Microsoft KQL** lowers `3,439 / 3,439` (`100.00%`) with live Docker Kustainer forward and round-trip parity tests. Added `-Ptck,tck-kql` and `-Ptck,tck-duckdb` gates to `publish-release.yml`.
- Release reactor (`21` modules), `dmn-generator-rust`, `editors/vscode`, `editors/mcp-app`, `docs-site`, and `dmnc` CLI versions bumped to `1.7.0`.

## [1.6.0] — 2026-12-19

### Added

- **Apache Kafka Streams `4.x` Integration (`KS-01`–`KS-06`, `dmn-integration-kafka-streams`, [ADR-0022](docs/architecture/adr/adr-0022-kafka-streams-integration-and-outcome-contract.md)):**
  - Added optional `io.finmsg.dmn:dmn-integration-kafka-streams` module pinned to Apache Kafka `4.1.0` (`provided`, zero `dmn-compiler` compile dependencies, zero impact on `dmn-runtime`).
  - Shipped immutable, thread-safe `DmnKafkaStreamsEvaluator` (`DmnRuntime` with optional `evaluateWithTrace`, Generated Java `forFunction`, and `DMNIR v1.0` canonical SHA-256), `DmnFixedKeyProcessorSupplier` (`FixedKeyProcessor` API with deterministic `recordTimestampInputKey` binding), and ergonomic `DmnKafkaStreamsTopology` (`enrich`, `enrichJson`, `enrichAndRoute`).
  - **Pluggable Kafka Streams Execution Runtimes ([ADR-0023](docs/architecture/adr/adr-0023-kafka-streams-pluggable-execution-runtimes.md)):** Added `DmnReloadableEvaluator` (lock-free `AtomicReference` mid-stream hot-reload with atomic `dmn.model.digest`/`dmn.model.version` header updates), `DmnWasmEvaluator` (sandboxed pure-Java Chicory runtime, `provided` scope, executing `dmn-generator-rust --target wasm` binaries), and `DmnRustFfmEvaluator` + `dmn-generator-rust --target cdylib` (zero-dependency JDK 25 Panama FFM native Rust `.so` bridge scoped to Linux `x86_64` / `aarch64` pods).
  - Shipped built-in lossless codecs for all three Kafka payload formats: zero-dependency `DmnLosslessJsonCodec` / `DmnLosslessJsonSerde` (conformance-verified against `docs/assets/exact-value-codec-vectors-v1.json`), `DmnProtobufRecordCodec` (`MessageOrBuilder`, `DynamicMessage`, `google.protobuf.Struct`, `Timestamp`, `Duration`), and `DmnAvroRecordCodec` (`logicalType: decimal`, temporals, unions; `org.apache.avro:avro:1.12.1` `provided`), all rejecting non-finite `NaN`/`Infinity`.
  - Implemented `dmn.outcome/1` `DmnOutcomeEnvelope`, `DmnOutcomeHeaders`, and `DmnTombstonePolicy` (`PASS_THROUGH_TOMBSTONE` default, `DROP_TOMBSTONE`, `EVALUATE_AS_EMPTY`), distinguishing FEEL `null` results from Kafka tombstones and routing malformed payloads / evaluation errors to DLQ topics without crashing stream threads.
  - Added CI-verified `examples/kafka-streams-enrichment/` (`KafkaStreamsEnrichmentExampleTest`), Testcontainers Kafka `4.1.0` KRaft broker test (`KafkaStreamsKRaftBrokerTest`), 16-thread concurrency & `DmnRuntime` vs. `DmnJavaGenerator` parity tests (`DmnKafkaStreamsConcurrencyAndParityTest`), `dmn-benchmarks` throughput benchmark (`KafkaStreamsThroughputBenchmarkTest`: `9,446 records/s` Generated Java / `3,513 records/s` `DmnRuntime` end-to-end with Lossless JSON + `TopologyTestDriver`), external consumer transitive-leakage verification (`tools/verify_external_consumer.py`), calibrated JaCoCo floor (`75.0%`), `publish-release.yml` TCK release gate, role diagrams in `dmn-integration-kafka-streams/README.md`, and [Apache Kafka Streams 4.x Developer Guide](docs/guides/kafka-streams-developer-guide.md).
- **Apache Spark SQL Developer Guide:** Added [docs/guides/spark-sql-developer-guide.md](docs/guides/spark-sql-developer-guide.md) and added Spark SQL and Kafka Streams guides to the Starlight `Data & Streaming` navigation.

### Fixed

- **Imported `DecisionService` Child Inputs & Decisions (OMG DMN TCK `#753`):** Fixed cross-namespace `DecisionService` reference deduplication and role checks in `DmnSemanticAnalyzer`, namespace-qualified `DecisionService` parameter/output lowering in `RuntimeIrLowerer`, `RuntimeExpressionLowerer`, `DmnIrRecordProducer`, `DmnGrpcGenerator`, and `TypedGrpcTckExecution`, and `namespacedInputs` invocable parameter resolution across all TCK runners.

### Changed

- **Official OMG DMN TCK Upgraded to `3,439 / 3,439` (`100.00%`):** Pinned `tck-official` to `83608b156ec261462f55d9826ea11bc44f3d9c7d` (`3,439` CL2/CL3 cases), verified **3,439 / 3,439 (100.00%)** across Java Interpreter, Direct Generated Java, Portable DMNIR Java, Apache Spark SQL (`0` fallback), Apache Flink SQL (`0` fallback), Generic gRPC, Typed gRPC, and Apache Kafka Streams `4.x` (`-Ptck,tck-kafka` / `KafkaStreamsTckExecutionTest`), regenerated the `3,439`-case `.dmnir` archive, and updated the TCK regression ratchet.
- **GitHub Actions Node 24 Upgrade:** Upgraded `actions/setup-node@v4` → `@v7` and `crazy-max/ghaction-import-gpg@v6` → `@v7` across `.github/workflows/`.
- Release reactor, `dmn-generator-rust`, `editors/vscode`, `editors/mcp-app`, `docs-site`, and `dmnc` CLI versions bumped to `1.6.0`.

## [1.5.2] — 2026-12-19

### Added

- **Interpreter Execution Tracing (`R16-07`):** Added `DmnRuntime.evaluateWithTrace(...)`, `DmnCompiledModel.evaluateWithTrace(...)`, and `dmnc eval --trace` exposing matched vs. selected rules, dynamically evaluated dependencies, and intermediate values.
- **Bounded Policy Replay Diff (`R16-08`):** Added `DmnPolicyDiff`, `dmnc diff <v1> <v2> --dataset <dataset.json>`, and MCP `dmn_diff_policy` comparing two model versions over a supplied dataset with FEEL-aware equality, exact `BigDecimal` parsing, and rule/dependency trace deltas.
- **Apache Flink Append-Only Streaming Enrichment Example (`R16-09`):** Added `examples/flink-streaming-enrichment/` and `FlinkStreamingEnrichmentExampleTest` demonstrating deterministic pure-CTE Flink SQL enrichment with null/malformed routing and caller-supplied `model_version` pass-through.
- **End-to-End Adoption Walkthrough (`R16-10`):** Added `examples/adoption-walkthrough/` and `AdoptionWalkthroughEndToEndTest` covering `check` → `test` → `synthesize` → `eval --trace` → `diff` → `compile (.dmnir)` → generated Java compilation and execution parity.
- **Unified Decision DevX Contracts & Exact-Value Codec (`R16-12`):** Froze `fixture/v1` JSON schema (`docs/assets/fixture-v1.schema.json`), exact-value codec golden vectors (`docs/assets/exact-value-codec-vectors-v1.json`), `dmn.outcome/1` status codes, and shared Java `io.finmsg.dmn.compiler.fixture` (`DmnFixtureLoader`, `DmnValueCodec`, `DmnOutcomeStatus`, `DmnFixtureException`).
- **Hardened CLI Fixtures, Exit Codes & Minimal Starter Workspace (`R16-13`):** Wired `DmnFixtureLoader` into both `dmnc diff --dataset` and MCP `dmn_diff_policy` (rejecting missing/non-object `inputs` with file/record/field paths), standardized CLI exit codes (`0` OK, `1` regression/test failure, `2` compile error, `3` malformed fixture/usage, `4` target unsupported) with `--next-step` hints, and added CI-verified `examples/starter-workspace/`.
- **VS Code "Try This Decision" Policy-Change Loop (`R16-14`):** Added `dmn/evaluateDecision` (DRG-derived required inputs, trace, and null-origin summary) and `dmn/compareScenario` (duplicate-and-compare + pinned-baseline threshold diff) to `dmn-lsp`, plus the `dmn.tryDecision` Webview panel with useful empty states, preserved inputs on error, and `WorkspaceEdit`-backed reviewed case saving.
- **Codex Plain-MCP Setup & Smoke Verification (`R16-15`):** Added `docs/guides/codex-mcp-setup.md` (with model-patch vs. expectation-update review separation and plain-MCP fallback) and CI-verified stdio JSON-RPC smoke test (`DmnDevxLspAndCodexSmokeTest`).
- **Unified Decision DevX `P1` Extension (`R16-16`..`R16-20`):**
  - **Schema Forms & Exact-Decimal Boundary Stepper (`R16-16`):** Added `DmnInputSchema`, `DmnBoundaryStepper` (exact `BigDecimal` stepping + flip-point detection), and `dmn/inputSchema` + `dmn/stepBoundary` LSP/VS Code integration.
  - **Rule-Match Gutters, Target Preflight & Multi-Hop Null Provenance (`R16-17`):** Added `DmnTargetPreflight`, multi-hop backward null-provenance chains, `dmn/ruleCoverage`, `dmn/targetPreflight`, VS Code inline winning/shadowed gutter decorations, and `dmn.targetProfile` preflight diagnostics.
  - **Replay Bundle, PR Review Card & CI Gates (`R16-18`):** Added `DmnPrReviewCard` (`dmnc diff --format pr-md`), `DmnEvidenceReport` (`--evidence .dmn-evidence.json`), `DmnReplayBundle` (`--bundle-out`), and `--fail-on-output-change` / `--fail-on-trace-change` CI regression gates.
  - **Session Recovery, Payload Sanitizer & Searchable Navigation (`R16-19`):** Added `DmnPayloadSanitizer` (`dmnc sanitize` redacting PII and flagging float-precision risks into `fixture/v1`), VS Code `workspaceState` session restore, redacted case export, and `dmn.searchDecisionSymbols`.
  - **Targeted Synthesis & Hit-Policy Overlap Explainer (`R16-20`):** Added `DmnTargetedSynthesizer` (honest `RUNTIME_CONFIRMED` / `NOT_FOUND_WITHIN_BUDGET` / `UNSUPPORTED_TARGET` status + `FIRST` vs. `UNIQUE` overlap explainer) and `dmn/synthesizeTarget` / `dmn/explainOverlaps` LSP & VS Code commands.
- **Unified Decision DevX `P2` Extension (`R16-21`..`R16-22`):**
  - **Onboarding & LSP Authoring (`R16-21`):** Added `DmnProjectScaffolder` (`dmnc init` + `dmnc doctor`), plus LSP and VS Code `signatureHelp`, `references`, cross-overlay safe `rename`, and diagnostic `codeAction` quick fixes.
  - **Watch, Affected Tests, Linting & Build Profiles (`R16-22`):** Added `DmnModelLinter` (`dmnc lint`, separating `PROVEN` findings from `HEURISTIC` recommendations), `DmnBuildProfile` (`dmnc build --profile`), `DmnAffectedTestSelector` (`dmnc test --affected` with conservative full-run fallback + SHA-256 digest), and `dmnc watch`.
- **Unified Decision DevX `P3` Bounded Pilot (`R16-23`):** Added `DmnCounterfactualSearcher` (`dmnc counterfactual` and `dmn/counterfactual` finding minimal runtime-confirmed field changes while honoring `immutableFields` and budget) and `DmnTraceReplay` (`dmn/traceReplay` ordered playback of recorded evaluation frames) with VS Code panel controls.
- **Decision Authoring & Delivery Tutorial:** Added [docs/guides/decision-authoring-tutorial.md](docs/guides/decision-authoring-tutorial.md) walking end-to-end from `dmnc init` through VS Code editing/stepping/counterfactuals, `dmnc` CI gates, Antigravity DMN Workbench MCP integration, and three JVM deployment modes (Interpreter, Generated Java, gRPC Sidecar).

### Fixed

- **VS Code, LSP, WASM & DMN Workbench Hardening:** Fixed WASM ABI schema-driven JSON input coercion (ISO dates and `$dmnType` envelopes in `dmn-generator-rust/src/wasm.rs`), improved error surfacing in the Live WASM Playground (`docs/assets/wasm/playground.mjs`), fixed VS Code DRG preview and Try-Decision panel / `dmn-lsp` edge cases, and upgraded the Antigravity DMN Workbench MCP App (`editors/mcp-app/`, `workbench.html`, and `plugin-template`).

### Changed

- **Architecture & Documentation Accuracy Pass (`R16-11`):** Updated architecture chapters, toolkit assets, module READMEs, `docs/ci-and-publishing.md`, and `tools/verify_documentation.py` to align with implemented APIs, separate future optimizations from implemented behavior, and enforce canonical TCK counts (`3,437` on `ce9dbb4fd378cd5e07f38282dd32ad253b22d940`) across maintained docs.
- **Security & CI Hardening:** Switched `DmnRuntime` external Java class lookup to `Class.forName(..., false, ...)`, added non-loopback bind warnings to `DmnGrpcSidecarMain`, added `dmn-generator-flinksql` to JaCoCo coverage floors (`docs/assets/coverage-floors-1.4.json`), and enabled `cargo clippy` in `.github/workflows/rust-ci.yml`.
- Release reactor, `dmn-generator-rust`, `editors/vscode`, `editors/mcp-app`, `docs-site`, and `dmnc` CLI versions bumped to `1.5.2`.

## [1.5.1] — 2026-12-13

### Added

- **Astro Starlight Documentation Site & Live WebAssembly Playground Upgrades (`R151-06`):**
  - Migrated the GitHub Pages documentation site to **Astro Starlight** (`docs-site/`, `.github/workflows/deploy-docs.yml`) with deterministic sync from `docs/`, Mermaid v11 rendering, Pagefind search, and `.decision` / FEEL syntax highlighting (`editors/vscode/syntaxes/decision.tmLanguage.json`).
  - Upgraded the Live WebAssembly Playground (`docs/playground.md`) with a full-screen Maximize/Restore portal, Light/Dark theme toggle, `.dmn` / `.decision` / `.dmnir` / `.wasm` artifact viewer and downloads, a 3-file **Payment Routing & Fees** multi-file ZIP showcase, and content-hash cache busting.
- **Release Evidence & CI Hardening (`R151-01`..`R151-05`):**
  - Added an explicit Apache Flink SQL TCK release gate (`-Ptck-flink -Dtck.requireFull=true`) and accounting artifact retention (`tck-accounting-optimized-flinksql-hybrid.json`) inside `verify-release` in `.github/workflows/publish-release.yml`.
  - Expanded `dmn-generator-rust/tests/wasm_abi.rs` across `0001`, `0087`, and `0014` fixtures (strings, nulls, nested records, booleans, exact `DECIMAL128`, lists, error envelopes), made missing `node` fail when `CI=true`, and wired Node.js `.wasm` ABI verification into `.github/workflows/rust-ci.yml`.
  - Added early `editors/vscode` TypeScript compile and `.vsix` packaging validation inside `verify-release` (before Maven Central deploy) and in `.github/workflows/ci.yml`, committed `editors/vscode/package-lock.json` for deterministic `npm ci`, and included `editors/vscode/*.vsix` in `checksums.sha256` (`tools/generate_checksums.py`).

### Changed

- **Documentation Refinement & Conformance Alignment (`R151-04`, `R151-07`):**
  - Restructured Starlight navigation and landing cards by adopter persona, removed internal Proposals, Module TODOs, and ideation/BMC links from the published site, and moved Performance & Benchmarks to Start Here.
  - Updated `docs/capabilities.md`, `docs/tck-conformance.md`, `docs/architecture/backend-parity-matrix.md`, `docs/roadmap.md`, `docs/modules.md`, `docs/guides/architect-guide.md`, and `README.md` to reflect all **8 execution backends** (`27,496 / 27,496` TCK outcomes including Apache Flink SQL) and exact `wasm_abi` parity scope.
- Release reactor, `dmn-generator-rust`, `editors/vscode`, `editors/mcp-app`, and `docs-site` versions bumped to `1.5.1`.

## [1.5.0] — 2026-12-10

### Added

- **WebAssembly Backend (`wasm32-unknown-unknown`) & Live Browser Playground (`R15-03`, `IDEA-010`):**
  - Added `--target wasm` to `dmn-generator-rust` compiling portable DMNIR `v1.0` artifacts into standalone, zero-dependency `.wasm` binaries (`dmn_alloc`, `dmn_dealloc`, `dmn_eval_json`, `dmn_schema_json`) with exact IEEE-754 `DECIMAL128` arithmetic, static `dmn_schema.json`, `dmn_wasm_host.mjs` (`loadDmnWasm` -> `{ instance, schema(), evaluate() }`), and an auto-generated `index.html` browser runner.
  - Added pre-compiled Small (`small-traffic-violation.wasm`), Medium (`medium-abigone.wasm`), and Big (`big-ch11-loan-origination.wasm`) benchmark showcase binaries (`tools/build_wasm_playground.py`), powering both `examples/wasm-browser-playground/` and the embedded MkDocs [Live WebAssembly Playground](docs/playground.md).
  - Added Playwright Chromium E2E verification (`tools/wasm-browser-e2e/`) wired into `.github/workflows/rust-ci.yml` and a step-by-step [WebAssembly Browser Tutorial](docs/guides/wasm-browser-tutorial.md).
- **Bounded MCP Server (`dmn-lsp --mcp`) & Interactive DMN Workbench MCP App (`R15-01`, `IDEA-014`):**
  - Shipped pure-Java, zero-dependency, workspace-sandboxed MCP stdio server inside `dmn-lsp-1.5.0-server.jar` exposing 11 tools (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_evaluate`, `dmn_drg_graph`, `dmn_compile_dmnir`, `dmn_export_dmn_xml`, `dmn_synthesize_scenarios`, `dmn_convert_to_decision`, `dmn_list_models`, `dmn_workbench`), fast pruned `resources/list`, and authoring prompts.
  - Added full `.dmn` XML support in `dmn_drg_graph` and `dmn_synthesize_scenarios`, plus the single-file **DMN Workbench MCP App** (`ui://dmn/workbench.html`, MIME `text/html;profile=mcp-app`) under `editors/mcp-app/` built with `@modelcontextprotocol/ext-apps` (interactive layered SVG DRG viewer, live evaluator, diagnostics/tests, and `.dmn` -> `.decision` converter).
  - Added live stdio JSON-RPC harness (`tools/test_mcp_stdio.mjs`) wired into `.github/workflows/ci.yml` and the [MCP Server & Workbench Tutorial](docs/guides/mcp-server-tutorial.md).
- **Apache Flink SQL Native Backend (`dmn-generator-flinksql`):**
  - Added 100% native OMG DMN TCK Apache Flink SQL generator (`3,437 / 3,437`), pure-CTE 3-tier throughput & plan benchmarks (zero hash-shuffle `HashEx=0` via algebraic `FLATTEN` unwrapping), and the [Apache Flink SQL Developer Guide](docs/guides/flink-sql-developer-guide.md).
- **Decision Scenario Synthesizer (`R15-02`, `IDEA-005`):**
  - Added `DmnScenarioSynthesizer`, `dmnc synthesize` CLI subcommand, and `dmn_synthesize_scenarios` MCP tool generating concrete `DmnRuntime`-verified boundary test witnesses and runnable `.decision` test blocks.
- **GraalVM Native Image gRPC Sidecar (`R15-04b`):**
  - Added `dmn-grpc-native` GraalVM Native Image sidecar packaging and CI verification.
- **VS Code Extension, `.dmn`/`.dmnir` -> `.decision` Converter & Pattern Catalog (`R15-05`):**
  - Added `DmnDslEmitter` and `dmn.convertToDecision` command converting `.dmn` XML and `.dmnir` into canonical `.decision` DSL, multiline `test` expressions, hyphenated FEEL parameters, editor-title Run button, build/install scripts (`scripts/install-vscode-plugin.sh`, `scripts/install-vscode-plugin.ps1`), [VS Code Plugin Tutorial](docs/guides/vscode-plugin-tutorial.md), and automated `.vsix` GitHub Release upload in `.github/workflows/publish-release.yml`.
  - Expanded composable `.decision` pattern catalog (`examples/pattern-catalog/`) and library usage examples (`examples/library-usage/`).

### Changed

- Release reactor, `dmn-generator-rust`, and `editors/vscode` version bumped to `1.5.0`.

## [1.4.0] — 2026-12-06

### Added

- **Cross-Provider DMN Benchmarks, Rust/Java AOT Optimizations & Pure-CTE Spark 4.2.0 (`R14-01`, `R14-02`, `R14-02b`):**
  - Added isolated 3-tier DMN 1.3 parity oracle and 7-engine cross-provider benchmark suite (`benchmarks/cross-provider/`: KIE `10.2.0`, jDMN `10.2.0`, jDMN AOT, Fluxnova `3.1.1` vs. Toolkit Interpreter, Generated Java, Standalone Rust, and pure-CTE Spark 4.2.0) plus a 100,000-unique worst-case payload anti-bias stress test and regenerated 3-page Executive Performance PDF ([docs/reports/dmn-compiler-toolkit-performance-executive-report.pdf](docs/reports/dmn-compiler-toolkit-performance-executive-report.pdf)).
  - **Standalone Rust (`RUST-OPT-01/02/03`):** Stack-inline `Coeff`/`Text`, stack-only `u128` `DECIMAL128` Moller-Granlund division, `pub mod typed`, `i64` table specialization, `evaluate_batch` + thin LTO, and zero-copy **Apache Arrow C Data Interface FFI** (`69M ops/s` Small, `263M ops/s` Medium batch, `1.38M ops/s` / `722 ns` OMG Ch. 11 Big; **3,437/3,437** Rust TCK).
  - **Generated Java (`JAVA-OPT-01/02`):** Demand-driven sub-DAG entrypoints, hoisted `BigDecimal` pool, zero-alloc `COLLECT`, bind elision, and unboxed scalar fast paths (`13.7M ops/s` Small, `3.44M ops/s` Medium, `209k ops/s` Big).
  - **Pure-CTE Spark SQL 4.2.0:** Multi-table batch (`1.01M rows/s`) and Structured Streaming integration harness (`SparkSqlMultiTableBatchAndStreamingIntegrationTest`) with 100% native execution (0 fallback) and exact `DmnRuntime` parity.
- **VS Code & `dmn-lsp` Phase 2 (`R14-05`):**
  - Added `textDocument/hover` (inferred/declared FEEL & record types, BKM signatures, record fields, constraint summaries), cross-file `textDocument/definition` (including record fields, import paths, and imported BKMs/types), imported-alias `.` completions, read-only one-way DRG preview (`dmn/drgGraph` + offline interactive SVG/Mermaid Webview with click-to-source navigation and last-good graph retention on transient syntax errors), and Command Palette `dmn.compileDmnIr` / `dmn.exportDmnXml` actions.
  - Added bundled `server/` JAR discovery and self-contained `.vsix` packaging (`editors/vscode/README.md`, [docs/guides/lsp-and-vscode-guide.md](docs/guides/lsp-and-vscode-guide.md)).
- **GraalVM Native Image Tooling & Standalone `dmnc` CLI (`R14-03`, `R14-04`):**
  - Shipped tested `META-INF/native-image/` reachability metadata in `dmn-runtime` (`NativeImageMetadataTest`) and `dmn-compiler` (`DmncNativeMetadataTest`, `--no-fallback`), opt-in `native-cli` Maven profile, 6-command `--zero-jdk` JVM-vs-native parity verifier (`tools/verify_dmnc_parity.py`), 3-OS GraalVM CE JDK 25 CI workflow (`.github/workflows/native-cli.yml`), and [GraalVM Native Image & `dmnc` CLI Guide](docs/guides/graalvm-native-guide.md).
- **Operational Hardening (`R14-06`):**
  - Delivered `FEEL-FUZZ-CI` (`FeelContinuousFuzzTest` + `.github/workflows/feel-fuzz.yml`), 16-thread multi-backend concurrency & `ExternalJavaPolicy` isolation stress tests (`DmnRuntimeAndBackendConcurrencyTest`), calibrated per-module JaCoCo coverage floors (`tools/verify_coverage_floors.py` + `docs/assets/coverage-floors-1.4.json` enforced in `.github/workflows/ci.yml`), gRPC host deployment boundary documentation, and formal `HARD-02` closure under Spark 4.2.0 default parser contract.
- **Release `1.5.0` Decision Gate (`R14-07`):**
  - Accepted [ADR-0028](docs/architecture/adr/adr-0028-release-1-5-capability-and-topology-decision.md) selecting `IDEA-014` (bounded MCP server + pattern catalog seed), `IDEA-010` (WebAssembly `wasm32`/WASI via `dmn-generator-rust`), and `IDEA-005` (MVP Decision Scenario Synthesizer) as Tier 1 `1.5.0` core deliverables, while keeping a single monorepo (`IDEA-017` NO-GO).

## [1.3.0] — 2026-12-04

### Added

- **DMNIR `v1.0` Compatibility Contract & Canonical-Wire SHA-256 Digest ([ADR-0027](docs/architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)):**
  - Graduated portable DMNIR from experimental `v0` to `v1.0` (`major=1, minor=0`, `semantics_version="finmsg-dmnir/1"`, `required_capabilities=["dmnir.v1"]`) while preserving retained `1.2.0` `v0` (`0.0`–`0.11`) reader compatibility and deterministic fail-closed rejection on unknown capabilities or unsupported major versions.
  - Implemented deterministic canonical-wire-bytes SHA-256 digesting in Java (`DmnIrCanonicalizer`) and zero-dependency Rust (`canonical.rs`, `wire::canonicalize_wire`, `dmn-generator-rust --sha256`), verified bit-for-bit identical across golden vectors `GV-01`..`GV-06` and 4 retained `1.2.0` `v0` fixtures.
  - Added versioned standalone Rust distribution packaging (`tools/package_rust_generator.py --verify --offline`) verified from clean directories outside the monorepo.
- **Official OMG DMN TCK Expanded to 3,437 Cases — 100.00% Compliance Across All 7 Backends + DMN XML Round-Trip:**
  - Updated pinned `tck-official` submodule to `ce9dbb4fd378cd5e07f38282dd32ad253b22d940` (**3,437 cases**, **172** deduplicated `.dmnir` `v1.0` artifacts).
  - Verified **3,437 / 3,437 (100.00%)** across all 7 execution backends (`optimized-interpreter`, `optimized-generated-java`, `optimized-generated-portable-java`, `dmnir -> rust`, `optimized-generated-sparksql-hybrid` with **0 fallback**, `optimized-generated-grpc`, and `optimized-generated-typed-grpc` = **24,059 / 24,059** backend outcomes) plus **10,311 / 10,311** DMNIR → DMN 1.3 / 1.5 / 1.6 XML round-trip executions.
- **DSL Authoring Foundations (`dmn-frontend-dsl` & `DmnDslCli`):**
  - Immutable `SourceSpan`, `SourceLineIndex` (with ANTLR4 code-point ↔ UTF-16 offset conversion and 0-based LSP 3.17 UTF-16 ranges for multiline and non-BMP Unicode), and `FeelSourceMap` propagated across declarations, embedded FEEL, and multi-file imports.
  - Comment-preserving canonical formatter (`DmnDslFormatter`) capturing hidden-channel `//` and `/* */` comments with zero comment loss and strict `format(format(x)) == format(x)` idempotence.
  - Machine-readable CLI output (`DmnDslCli --format text|json`), canonical `sha256` reporting, and documented exit codes (`0`/`1`/`2`).
- **Pure-Java LSP 3.17 Server (`dmn-lsp`) & Bounded VS Code Extension (`editors/vscode`):**
  - Added `dmn-lsp` (shaded `dmn-lsp-1.3.0-server.jar`) backed directly by `dmn-compiler`, `dmn-frontend-dsl`, `DmnDslFormatter`, and `DmnDslTestRunner` (no duplicate TypeScript FEEL parser), supporting unsaved cross-file overlays (`OverlayDmnModelResolver`), versioned stale-result discard, `$/cancelRequest`, live diagnostics, comment-safe formatting, bounded completions, and `dmn.runTests`.
  - Added `editors/vscode` with TextMate syntax highlighting, thin stdio LSP client, and VS Code Test Explorer (`vscode.TestController`) integration.
- **Release, Compatibility & Regression Verification Gates (`R13-06`):**
  - `P19.1` 3,437-case TCK regression ratchet (`tools/verify_tck_ratchet.py`, `docs/assets/tck-ratchet-baseline-3437.json`).
  - `P17.4` clean external consumer smoke verifier (`tools/verify_external_consumer.py`) covering external Maven + CLI + Rust tarball consumption.
  - Automated Java public API & Protobuf wire-compatibility gate (`tools/verify_api_and_wire_compat.py`, `docs/assets/api-baseline-1.3.json`).
  - Reproducible internal JMH 1.37 benchmark baseline (`docs/assets/jmh-baseline-1.3.json`).
- **End-to-End Data Quality Adoption Example (`examples/data-quality-adoption/`):**
  - Reusable BKM library (`dq-library.decision`) + multi-file payment quality model (`payment-quality-check.decision`) verified end-to-end across comment-safe formatting, inline tests, DMNIR `v1.0` + SHA-256, DMN 1.6 XML round-trip, and zero-JVM Rust execution parity (`DataQualityAdoptionExampleTest`, `tools/verify_adoption_example.py`).
- **Documentation & Manuals:**
  - Added unified [User Manual](docs/guides/user-manual.md), [LSP & VS Code Extension Guide](docs/guides/lsp-and-vscode-guide.md), [Standalone Rust Generator Guide](docs/guides/rust-generator-guide.md), updated [Java Developer Guide](docs/guides/developer-guide.md), and module `README.md` / TODO documentation for all 16 reactor modules and standalone crates.

### Changed

- Slimmed Maven Central release bundle by >80% (from ~77 MB in `1.2.0` to ~14 MB projected in `1.3.0`) by passing `--no-fonts` to JDK 25 `maven-javadoc-plugin` and keeping fat CLI/LSP uber-JARs unattached to Maven Central (built in `target/` for local use and GitHub Releases).
- Release reactor, `dmn-generator-rust`, and `editors/vscode` version: `1.3.0`.

---

## [1.2.0] — 2026-11-26

### Added

- **100% official OMG DMN TCK compliance across all 7 execution backends (3,407 / 3,407 cases each on pinned TCK revision `5cd912f281831bc535e710aba435e16de198028a`):**
  - **Portable DMNIR Java (`dmnir -> java`)**: 3,407 / 3,407 (100.00%) via 151 deduplicated, bounded-verified `.dmnir` Protobuf artifacts (`dmn-tck`, 1.36 MB) and parallel batch `javac`.
  - **Standalone Rust (`dmnir -> rust`)**: 3,407 / 3,407 (100.00%) compiled and executed directly from `.dmnir` artifacts with zero JVM runtime dependency (`dmn-generator-rust`).
  - **Java Interpreter (`optimized-interpreter`)** & **Direct Generated Java (`optimized-generated-java`)**: 3,407 / 3,407 (100.00%) each.
  - **Spark SQL (`optimized-generated-sparksql-hybrid`)**: 3,407 / 3,407 native (100.00%, 0 fallback).
  - **Generic gRPC (`optimized-generated-grpc`)**: 3,407 / 3,407 (100.00%) over real HTTP/2 and binary Protobuf.
  - **Model-specific Typed gRPC (`optimized-generated-typed-grpc`)**: 3,407 / 3,407 (100.00%) across 3,510 completed typed RPCs.
- **Portable Structured DMNIR (`dmn-ir-protobuf`, `dmn-ir-codec`, schemas `0.0`–`0.11`)**: Typed, resolved, bounded-verified binary Protobuf IR supporting scalars, expressions, named records, boxed contexts, temporals, decision tables, field constraints, collections, filters, built-in calls, named FEEL BKMs, inline closures, and decision services ([ADR-0026](docs/architecture/adr/adr-0026-structured-portable-dmnir.md)).
- **Artifact-only DMN 1.3 / 1.5 / 1.6 XML Regeneration (`DmnIrScalarDmnExporter`)**: Synthesizes conforming DMN XML (default DMN 1.6, plus DMN 1.5 and DMN 1.3) directly from `.dmnir` without original source XML; verified across all 151 TCK artifacts (3,407 / 3,407 cases on each of DMN 1.3, 1.5, and 1.6 = 10,221 round-trip executions) and multi-file `dmn-models` suites (`discount-calculation`, `loan-approval`, `order-fulfillment`, `data-quality`).
- **`.decision` Authoring DSL (`dmn-frontend-dsl`) & Runnable CLI (`dmn-compiler-1.2.0-cli.jar`)**:
  - IDE-ready ANTLR4 grammar (`DecisionDsl.g4`), canonical formatter, bounded parser with `line:column` diagnostics, DMN 1.6 `Definitions` protobuf lowerer, and `DmnModelLoader` auto-dispatch alongside `.dmn` XML.
  - Inline `test` blocks executed by `DmnDslTestRunner` and stripped from production `.dmnir` payloads (byte-identical artifacts with vs. without tests).
  - Standalone shaded CLI (`DmnDslCli`) supporting `check`, `format [--write]`, `test`, `compile --out <model.dmnir>`, and `export --out <dir> [--dmn-version 1.6|1.5|1.3]`. See the [Authoring DSL guide](docs/dsl.md).

### Changed

- CI performs one full reactor/TCK build per product change, replacing four
  reactor builds; all optimized backends retain the full 3,407-case official inventory.
  PR and main checks replace duplicate feature-branch push runs. Documentation
  and repository-tooling changes use lightweight checks; release verification
  combines packaging and TCK into one clean build.
- Release workflows use checksum-verified Maven 3.9.12 and require Central API
  `PUBLISHED` status, addressing the initial 1.1.0 upload rejection and false-green
  upload result without changing the release tag.
- Release reactor version: `1.2.0`.

---

## [1.1.0] — 2026-10-30

### Added

- **100% native Spark SQL TCK conformance:** all 3,391 pinned official cases
  execute and match expected results, with zero fallback, failures, errors or
  compilation blocks. See the [conformance record](docs/tck-conformance.md).
- Spark SQL and gRPC modules are included in the default Maven reactor and release.
- Generated model-specific typed gRPC Java engines/handlers and a separately
  accounted official TCK backend (`tck.backend=typed-grpc`), using actual
  HTTP/2/protobuf requests, including direct BKM/decision-service invocation.
- **100% generic gRPC TCK conformance**: all 3,391 pinned official cases executed
  through generated production handlers over real HTTP/2 and binary protobuf,
  with 3,391 completed responses matching expected results and zero failures,
  errors, compilation blocks or exclusions. Generated Java executes the models;
  model-specific typed services remain outside this checkpoint. See the
  [retained evidence](docs/tck-conformance.md#generic-grpc-checkpoint-2026-10-27).
- Compatible generic gRPC fields for named BKM/decision-service invocation:
  request `invocable_name` and `arguments`, response `invocation_result`.

### Fixed

- Upgrade AssertJ to 3.27.7 and MkDocs Material to 9.7.7 to address the reported
  XML assertion XXE and documentation search-suggestion XSS vulnerabilities.
- External Java calls are denied by default across interpreter, generated Java,
  Spark and gRPC; hosts can explicitly permit exact targets through their policy.
- TCK reporting uses Surefire 3.5.5 without duplicating successful-test stdout
  and stderr in XML. Console logs, XML case results and failed-test diagnostics
  remain available. This removes report-file replay that delayed the fork exit
  acknowledgement. Full interpreter, Spark and typed gRPC TCK runs each passed
  all 3,391 cases and exited without the shutdown warning. The default fork
  channel and original shutdown timeout are retained.
- Preserve explicit null decision outputs, nested null list/context members,
  offset/zoned temporal values and dependent decision evaluation across gRPC.
- Preserve compiler decision slot metadata when decision services occur between
  decisions in a model.

### Changed

- Release reactor version: `1.1.0`. The Spark SQL and gRPC modules were excluded
  from the default `1.0.0` release reactor. Their deployment and compatibility
  boundaries remain documented separately from pinned TCK conformance.
- **Breaking typed protobuf replacement:** regenerate typed clients and servers.
  Model-specific nullable wrappers replace primitive defaults, exact decimal
  strings replace `double`, and list containers preserve nested/empty lists and
  null members. Explicit validation inputs retain FEEL invalid-type behavior.
  The generic Evaluate protobuf contract is unchanged. All 3,391 official typed
  TCK cases now pass over 3,494 completed RPCs, with zero failures, execution
  errors, unsupported cases or compilation errors; the old baseline is retained
  separately. See the [typed checkpoint](docs/tck-conformance.md#typed-grpc-checkpoint-2026-10-29).

---

## [1.0.0] — 2026-09-22

### Added
- **First General Availability (GA) Production Release**: Full production-ready DMN Compiler Toolkit for high-throughput JVM decision evaluation and code generation.
- **Differential Parity Test Suite**: Added `DmnOptimizerDifferentialParityTest` verifying execution parity between optimized IR and baseline runtime evaluations across decision expressions.
- **Optimized Between Operator Evaluation**: Streamlined runtime evaluation in `DmnRuntime` for range / between boundary checks.
- **100% OMG DMN 1.5 Conformance**: 3,391/3,391 CL2/CL3 test cases verified with 100% pass rate on both the interpreter and ahead-of-time (AOT) Java source generator (`dmn-generator-java`).
- **Comprehensive Documentation & CI Automation**: Complete 31-chapter architectural guide, multi-persona developer tutorials, automated documentation verification, and cryptographic artifact signing.

---

## [1.0.0-rc.3] — 2026-09-07

### Added
- Standardized compile-time constant folding for `between` expressions (`RuntimeBetweenExpression`) in `ConstantFoldingPass`.
- Added single-evaluation supplier lambda binding for non-trivial compound `between` expressions in `JavaExpressionEmitter` to prevent redundant evaluation.

### Changed
- Upgraded `ConstantFoldingPass` division precision to IEEE 754R `MathContext.DECIMAL128` (34 decimal digits).
- Normalized numeric literal parsing in `AlgebraicSimplificationPass` (`isZeroConstant`, `isOneConstant`) using `BigDecimal.compareTo` to recognize and simplify decimal representations (`0.00`, `1.000`).
- Bumped reactor version to `1.0.0-rc.3` across all Maven modules.

---

## [1.0.0-rc.2] — 2026-09-07

### Changed
- Removed orphaned `examples/consumer-verification/` standalone directory and centralized external consumer integration verification inside `dmn-smoke-test`.
- Reconciled `dmn-smoke-test/pom.xml` with `<maven.deploy.skip>true</maven.deploy.skip>` to prevent non-deployable test harness artifacts from being published.
- Bumped reactor version to `1.0.0-rc.2` across all Maven modules.

---

## [1.0.0-rc.1] — 2026-09-06

### Added
- **100% OMG DMN 1.5 TCK Conformance**: Achieved 100% strict self-verified conformance across all 3,391 declared CL2/CL3 test cases (6,782/6,782 backend outcomes) for both `DmnInterpreter` and `dmn-generator-java` (`OfficialTckSuiteTest`, `dmn-tck-runner/tck-accounting.json`).
- **High-Performance Compiler & Runtime Architecture**: 31 comprehensive architecture chapters fully harmonized with strict section numbering and verified traceability.
- **Zero-Dependency AOT Java Generator (`dmn-generator-java`)**: Generates strongly-typed, reflection-free Java source code with sub-microsecond evaluation latency.
- **Spark SQL CTE Generator (`dmn-generator-sparksql`)**: Pure Spark / Databricks SQL expression generation with zero UDFs and pure CTE graphs.
- **gRPC Decision Service Dynamic Adapter (`dmn-grpc`)**: Low-latency Protobuf-backed dynamic gRPC evaluation service.
- **Dual-Engine Neutral Grey Mermaid Visualizations**: 166 architecture diagrams styled consistently across GitHub and MkDocs.
- **Persona-Tailored Documentation Guides**: Enterprise Architect, JVM Developer, and DMN Modeler guides with interactive TCK Conformance Dashboard.
- **Automated Documentation Deployment**: GitHub Actions integration deploying strict MkDocs static site to GitHub Pages.
- **Security Policy & Vulnerability Intake**: Created `SECURITY.md` defining supported versions (`1.0.x`), private disclosure paths, and SLA guidelines.
- **Multi-Threaded Scalability & Benchmarks (`dmn-benchmarks`)**: JMH benchmark suite with multi-threaded throughput and latency metrics across standard reference models.
- **Hostile Input & Parser Fuzzing Test Suite**: `FeelParserFuzzAndHostileInputTest` verifying safe syntax error recovery, 200-depth recursion resilience, adversarial Unicode handling, and randomized token fuzzing without crashes.
- **External Consumer Smoke Test Suite (`dmn-smoke-test`)**: Dedicated reactor module verifying end-to-end consumer compilation, dynamic evaluation, and in-memory Java code generation via public API contracts.
- **Architecture Decision Records (ADR-0016 – ADR-0019, ADR-0025)**: Documenting naming policies, dependency boundaries, schema evolution, dynamic gRPC models, and Runtime IR persistence.
- **GitHub Governance & Issue Templates**: Added `.github/ISSUE_TEMPLATE/bug_report.yml`, `feature_request.yml`, `config.yml`, and `.github/PULL_REQUEST_TEMPLATE.md`.
- **Automated Release Train & Checksum Tooling**: Cryptographic checksum manifests (SHA-256 / SHA-512) and release note generators.

### Changed
- Extracted internal ideation proposals into dedicated private repository `finmsg-io/dmn-compiler-toolkit-ideation`.
- Set reactor versions to `1.0.0-rc.1` across all modules.
- Upgraded Spark to 4.2.0, resolving internal transitive dependency convergence conflicts.
- Enforced strict code formatting via Spotless (`palantir-java-format`) across all Java source files.
- Upgraded Jacoco coverage plugin (0.8.14) with full JDK 25 bytecode analysis support.
- Configured Maven Enforcer to require Maven ≥ 3.9 and JDK 25 LTS.
