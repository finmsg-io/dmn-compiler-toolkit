# Roadmap

Last reviewed: 2026-12-29

<!-- generated-toc:start -->
## Table of contents

- [`v1.8.0` (Planned) — Ecosystem Packaging & Enterprise Adoption](#v180)
- [`v1.7.0` (Released) — Microsoft KQL, DuckDB SQL, OR-Tools CP-SAT, DevX & Starlight Polish](#v170)
- [`v1.6.0` — Apache Kafka Streams 4.x Integration & OMG DMN TCK 3,439 Conformance](#v160)
- [`v1.5.2` — Adoption Workflow, Explainability, Policy Replay & Unified Decision DevX](#v152)
- [`v1.5.1` — Release Evidence Hardening, Astro Starlight Docs & Playground Polish](#v151)
- [`v1.5.0` — WebAssembly, Apache Flink SQL, Bounded MCP Server & Scenario Synthesis](#v150)
- [`v1.4.0` — Multi-Backend Performance, Arrow FFI, LSP Phase 2, GraalVM `dmnc` CLI & Hardening](#v140)
- [`v1.3.0` — `DMNIR v1.0`, Canonical Digest, LSP Phase 1 & Regression Ratchets](#v130)
- [`v1.2.0` — Portable Structured DMNIR, `.decision` Authoring DSL & Standalone Rust](#v120)
- [`v1.1.0` — Spark SQL & gRPC Backends](#v110)
- [`v1.0.0` — Compiler Foundation, 100% Java TCK & Static Optimizer](#v100)
<!-- generated-toc:end -->

<a id="v180"></a>
## `v1.8.0` (Planned) — Ecosystem Packaging & Enterprise Adoption

- [x] **P0 — Conformance & Release Hardening:** Finish post-`1.7.0` DuckDB `distinct values` ordering (`3,439 / 3,439` live `jdbc:duckdb:` parity) and Flink SQL ordered literal-list `for` loop fixes; align PR, `main`, and release TCK gates (Flink SQL, Kafka Streams, KQL, DuckDB) with Linux CI confirmation and regression coverage for ordering, duplicates, and nulls
- [ ] **P1 — dbt Packaging MVP (`IDEA-032`, `dmn-packaging-dbt`):** Start with **DuckDB** for local adoption and add **Spark SQL** packaging; emit single-model SQL, `{{ source() }}` / `{{ ref() }}` bindings, `_models.yml` schema metadata with canonical `DMNIR v1.0` SHA-256 digest provenance, and fixture-derived dbt 1.8+ unit tests passing pinned `dbt build` in CI (including decimal, null, and policy-error cases). *(Multi-model DRG packaging and additional warehouse dialects deferred.)*
- [ ] **P1 — IntelliJ Platform Plugin MVP (`IDEA-028`, `editors/intellij`):** Community & Ultimate IntelliJ plugin via **LSP4IJ** driving out-of-process `dmn-lsp` with `.decision` highlighting, live diagnostics, navigation/rename, formatting, inline `test` runner (`SMTestRunner`), compile/export/convert actions, offline read-only DRD preview, installable plugin ZIP, and reliable server startup/restart. *(Full VS Code workbench parity and graphical editing deferred.)*
- [ ] **P1 (Pilot-Gated) — Dapr Integration MVP (`IDEA-033`, `dmn-integration-dapr`):** Conditional on concrete adopter demand; native gRPC deployment templates plus a thin Pub/Sub `AppCallback` adapter with explicit `dmn.outcome/1` retry and error-routing behavior, backed by local container integration tests (invocation, event processing, duplicate delivery, failure routing, and latency overhead). *(Configuration-driven hot reload and substantial Workflow SDK integration deferred.)*
- [ ] **P2 — Policy Replay Adoption Example:** End-to-end documented, CI-tested workflow: author a policy, generate a dbt package, replay two versions over a historical dataset, and produce a reviewable change report with exact changed-row counts and model provenance
- [ ] *(Optional Stretch — pick at most one)* **Smart Payment Routing & Liquidity Optimizer Showcase (`IDEA-013`)** OR **Cloud & Distributed Benchmark Harness — Phase 1 (`IDEA-030`)** (narrowly scoped with one reproducible runner). *(Python wheels `IDEA-025`, Polars `IDEA-024`, Go `IDEA-026`, and hosted customer sandbox `IDEA-031` deferred to `v1.9.0+`.)*

<a id="v170"></a>
## `v1.7.0` (Released) — Microsoft KQL, DuckDB SQL, OR-Tools CP-SAT, DevX & Starlight Polish

- [x] **Microsoft KQL Backend (`KQL-01`–`KQL-04`, [ADR-0029](architecture/adr/adr-0029-microsoft-kql-backend.md)):** Pure-KQL generator (`dmn-generator-kql`) for Azure Data Explorer, Microsoft Fabric Real-Time Intelligence, and Microsoft Sentinel (`128-bit decimal`, `.create-or-alter function`, `DmnTargetPreflight`, `dmnc compile --target kql`, `3,439 / 3,439` native pure KQL lowering, live Docker Kustainer parity on CI, Sentinel example & [Microsoft KQL Developer Guide](guides/kql-developer-guide.md))
- [x] **KQL-to-DMN Reverse Compiler & Rule Auditor (`IDEA-029` MVP):** `DmnKqlImporter`, `dmnc import --from kql --verify-cpsat`, and MCP tool `dmn_import_kql` lifting stateless KQL `case`/`iff`/`extend`/`where`/`in`/`between` rules into compiling `.decision` models while isolating stateful `summarize`/`join` stages
- [x] **Native DuckDB SQL Backend (`IDEA-023`):** Pure zero-UDF `dmn-generator-duckdb` (`dmnc compile --target duckdb`, `dmnc loadgen --target duckdb`, `DuckDbConstantFolder`, `DuckDbNativeCodec`, `SqlRangeTreeOptimizer`), achieving **`3,439 / 3,439` (`100.00%`)** native pure DuckDB SQL lowering (`-Ptck,tck-duckdb`) plus live embedded `jdbc:duckdb:` parity & `read_json_auto` JSONL replay tests ([DuckDB SQL Guide](guides/duckdb-sql-developer-guide.md))
- [x] **Spark SQL & Flink SQL Performance Tuning (`SQL-OPT-01`–`SQL-OPT-03`):** Shared CTE Common Subexpression Elimination (CSE), 64 KB Janino Whole-Stage CodeGen stage splitting, bounded `DECIMAL(18,s)` / `BIGINT` narrowing, balanced binary range-tree `CASE` lowering, and verified benchmarks
- [x] **Google OR-Tools Formal Verifier & Optimizer (`OR-01`–`OR-03`, [ADR-0030](architecture/adr/adr-0030-ortools-cpsat-formal-verifier.md)):** Optional `dmn-verifier-ortools` (`CP-SAT`, zero impact on `dmn-runtime`) for mathematical completeness/overlap/dead-rule proofs (`dmn_prove_table_health`), optimal counterfactuals (`dmnc counterfactual --solver cp-sat`, `dmn_counterfactual`), dynamic fraud threshold calibration (`dmn_calibrate_thresholds`), 100%-coverage DRG witness synthesis, and VS Code "Prove Table Health" CodeLens
- [x] **DevX, Load Generation & Flagship Showcase (`DEVX-17`, `IDEA-019`):** Live side-by-side KQL / Spark SQL / Flink SQL / DuckDB SQL preview in VS Code & MCP Workbench, `dmnc init --target kafka|spark|flink|kql|rust|wasm`, deterministic multi-target performance load generator (`dmnc loadgen --target kafka|spark|flink|kql|duckdb|grpc`), and turnkey ISO 20022 Payment Sanctions Triage showcase (`examples/sanctions-triage/`)
- [x] **Astro Starlight Information Architecture & Print-to-PDF (`DOC-UX-02`, `DOC-UX-03`):** 7-group task-based navigation, [Choose Your Path](choose-your-path.md) persona routing, [Standards & External Resources](standards-and-resources.md), consolidated header **Print / PDF** menu (single page + full `/print-all/` handbook), and live `tck-dashboard.html` publishing
- [x] **Incubating → Established Graduation (`GRAD-01`–`GRAD-03`):** Graduated all capabilities in [Capability Maturity](capabilities.md) to **`Established`**: WebAssembly `wasm32` (11-model Node.js CI + frozen `wasm_abi` v1 contract), Bounded MCP Server & DMN Workbench (**17-tool** golden schema contract + Playwright UI E2E + What-If & Import KQL UI), GraalVM Native `dmnc` CLI (11-command zero-JDK parity + SHA-256 3-OS release archives), Microsoft KQL, DuckDB SQL, and OR-Tools CP-SAT

<a id="v160"></a>
## `v1.6.0` — Apache Kafka Streams 4.x Integration & OMG DMN TCK 3,439 Conformance

- [x] **Apache Kafka Streams `4.x` Integration (`KS-01`–`KS-06`, [ADR-0022](architecture/adr/adr-0022-kafka-streams-integration-and-outcome-contract.md)):** Added `dmn-integration-kafka-streams` (`kafka.version = 4.1.0` and `avro.version = 1.12.1` `provided`), `DmnKafkaStreamsEvaluator`, `DmnFixedKeyProcessorSupplier`, `DmnKafkaStreamsTopology`, `DmnLosslessJsonSerde`, `DmnProtobufRecordCodec`, `DmnAvroRecordCodec` (`logicalType: decimal`), `dmn.outcome/1` envelope & headers, `DmnTombstonePolicy`, CI-verified `examples/kafka-streams-enrichment/`, Testcontainers Kafka `4.x` KRaft integration test, 16-thread concurrency & Generated-Java parity tests, `3,439 / 3,439` Kafka Streams TCK release gate, `dmn-benchmarks` throughput benchmark (`9,446 records/s` Generated Java), external consumer transitive-leakage check, and [Apache Kafka Streams 4.x Developer Guide](guides/kafka-streams-developer-guide.md)
- [x] **Official OMG DMN TCK Upgraded to `3,439 / 3,439` (`100.00%`, `TCK-01`):** Upgraded `tck-official` to `83608b156ec261462f55d9826ea11bc44f3d9c7d` (adding `#753` imported child inputs and decisions in `0085-decision-services`), fixed cross-namespace `DecisionService` lowering across semantic analysis, Runtime IR, DMNIR, and gRPC, regenerated the `3,439`-case `.dmnir` archive, and verified `3,439 / 3,439` across all engines
- [x] **Documentation & CI Modernization:** Added [Apache Spark SQL Developer Guide](guides/spark-sql-developer-guide.md), updated Starlight `Data & Streaming` navigation, and upgraded GitHub Actions to Node 24 (`v7`)
- [x] **Pluggable Kafka Streams Execution Runtimes ([ADR-0023](architecture/adr/adr-0023-kafka-streams-pluggable-execution-runtimes.md)):** Added `DmnReloadableEvaluator` (lock-free atomic hot-reload), `DmnWasmEvaluator` (sandboxed pure-Java Chicory runtime, `provided` scope, verified live with `small-traffic-violation.wasm`), and `DmnRustFfmEvaluator` + `dmn-generator-rust --target cdylib` (zero-dependency JDK 25 Panama FFM bridge for Linux `x86_64` / `aarch64` pods)
- [x] **Documentation UX & Executive Positioning (`DOC-UX-01`):** Added top-level **Business & Engineering Leadership** ([Business & IT Sponsors](guides/business-value-and-sponsors.md), [Engineering Managers](guides/engineering-manager-guide.md)) and directly openable **User Guides** sections to the Astro Starlight navigation bar, plus a gains-first **Performance Gains at a Glance** overview in [Performance & Benchmarks](guides/performance-and-benchmarks.md)

<a id="v152"></a>
## `v1.5.2` — Adoption Workflow, Explainability, Policy Replay & Unified Decision DevX

- [x] **Interpreter Tracing & Explainability (`R16-07`):** Added zero-overhead-when-disabled `DmnRuntime.evaluateWithTrace(...)`, `DmnCompiledModel.evaluateWithTrace(...)`, `dmnc eval --trace`, and MCP `dmn_evaluate` `trace: true` capturing matched vs. selected rules, dynamic dependencies, and intermediate values
- [x] **Bounded Policy Replay Diff & CI Gates (`R16-08`, `R16-18`):** Added `DmnPolicyDiff`, `dmnc diff` (`--dataset`, `--format pr-md`, `--evidence`, `--bundle-out`, `--fail-on-output-change`, `--fail-on-trace-change`), and MCP `dmn_diff_policy` (12th MCP tool) with FEEL-aware equality and deterministic replay bundles
- [x] **Adoption Examples & Walkthroughs (`R16-06`, `R16-09`, `R16-10`):** Added CI-verified Apache Flink 2.3.1 streaming enrichment example (`examples/flink-streaming-enrichment/`), end-to-end Payment Release adoption walkthrough (`examples/adoption-walkthrough/`), starter workspace (`examples/starter-workspace/`), and [Decision Authoring & Delivery Tutorial](guides/decision-authoring-tutorial.md)
- [x] **Unified Decision DevX (`R16-12`..`R16-23`):** Froze `fixture/v1`, `DmnValueCodec`, and `dmn.outcome/1` exit codes; delivered `dmnc init`/`doctor`/`lint`/`build --profile`/`test --affected`/`watch`/`sanitize`/`counterfactual`; upgraded `dmn-lsp`, VS Code (`Try This Decision`, exact-decimal boundary stepper, live rule gutters, target preflight, multi-hop null provenance, overlap explainer, `signatureHelp`/`references`/`rename`/`codeAction`, counterfactuals & trace replay), and Antigravity DMN Workbench MCP App

<a id="v151"></a>
## `v1.5.1` — Release Evidence Hardening, Astro Starlight Docs & Playground Polish

- [x] **Explicit Flink SQL Release Gate (`R151-01`):** Added `-Ptck-flink -Dtck.requireFull=true` verification and accounting artifact retention (`tck-accounting-optimized-flinksql-hybrid.json`) to `.github/workflows/publish-release.yml`
- [x] **Expanded WebAssembly ABI Conformance (`R151-02`):** Multi-fixture `wasm_abi.rs` verification (`0001`, `0087`, `0014`) with mandatory Node.js execution in `rust-ci.yml` and exact parity-boundary documentation
- [x] **Early Editor VSIX Validation & Checksums (`R151-03`, `R151-05`):** Committed `editors/vscode/package-lock.json`, validated TypeScript compile + VSIX packaging before Maven Central upload, and included `.vsix` in `checksums.sha256`
- [x] **Astro Starlight Documentation Site & Playground Upgrades (`R151-06`, `R151-07`):** Migrated GitHub Pages to Astro Starlight (`docs-site/`) with Pagefind search, Mermaid v11, `.decision`/FEEL syntax highlighting, full-screen/light-theme Live WASM Playground with artifact viewer & multi-file ZIP showcase, and persona-driven documentation cleanup

<a id="v150"></a>
## `v1.5.0` — WebAssembly, Apache Flink SQL, Bounded MCP Server & Scenario Synthesis

- [x] **WebAssembly (`wasm32`) & Live Browser Playground (`R15-03`):** Zero-dependency `--target wasm` backend via `dmn-generator-rust` (`pub mod wasm_abi`, `dmn_wasm_host.mjs`), Playwright browser E2E, and embedded showcase playground
- [x] **Apache Flink SQL (`R15-04a`):** Native pure-CTE Flink SQL backend achieving **3,437 / 3,437 (100.00%, `0` fallback)** OMG DMN TCK conformance
- [x] **Bounded MCP Server & DMN Workbench MCP App (`R15-01`, `R15-08`):** Workspace-sandboxed stdio MCP server (`dmn-lsp --mcp`) exposing 11 tools, `.dmn` XML support, and interactive single-file DMN Workbench UI (`ui://dmn/workbench.html`)
- [x] **Decision Scenario Synthesizer (`R15-02`):** `DmnScenarioSynthesizer`, `dmnc synthesize`, and `dmn_synthesize_scenarios` MCP tool
- [x] **GraalVM Native Sidecar, CLI, DSL & LSP Upgrades (`R15-04b`, `R15-09`..`R15-13`):** `dmn-grpc-native` sidecar, `dmnc` CLI UX & native `dmn-lsp` support, `.dmn`/`.dmnir` → `.decision` converter, VS Code VSIX release upload, and Spark SQL benchmark hardening

<a id="v140"></a>
## `v1.4.0` — Multi-Backend Performance, Arrow FFI, LSP Phase 2, GraalVM `dmnc` CLI & Hardening

- [x] **Generated Java (`JAVA-OPT-01` + `JAVA-OPT-02`):** Hoisted `RuntimeType` and `BigDecimal` pools, demand-driven sub-DAG entrypoints, zero-allocation `COLLECT` accumulators, and unboxed scalar fast paths (`13.70M` Small / `3.44M` Medium / `209.5k` Big ops/s in forked JMH)
- [x] **Standalone Rust (`RUST-OPT-01`..`03`) & Zero-Copy Arrow FFI:** Native `Copy` `pub mod typed` structs, Möller-Granlund 2-by-1 division, static `i64` decision tables, `evaluate_batch` slices, and zero-dependency Apache Arrow C Data Interface (`pub mod arrow_ffi`)
- [x] **Pure-CTE Spark SQL 4.2.0** batch (`946k` S / `358k` M / `52k` Big rows/s, `0` UDFs) & Structured Streaming integration tests
- [x] **`dmn-lsp` Phase 2 & VS Code Extension:** Hover, cross-file go-to-definition, read-only DRG preview (`dmn/drgGraph`), compile/export commands, and self-contained VSIX packaging
- [x] **GraalVM Native Image & `dmnc` CLI:** Reachability metadata (`META-INF/native-image/`), `native-cli` Maven profile, and 3-OS CI workflow (`.github/workflows/native-cli.yml`)
- [x] **Hardening (`R14-06`):** `FEEL-FUZZ-CI`, 16-thread multi-backend concurrency & `ExternalJavaPolicy` isolation test, calibrated JaCoCo coverage floors (`tools/verify_coverage_floors.py`), and `HARD-02` closure
- [x] **Release 1.5 capability & topology decision gate:** [ADR-0028](architecture/adr/adr-0028-release-1-5-capability-and-topology-decision.md) (keep single monorepo)

<a id="v130"></a>
## `v1.3.0` — `DMNIR v1.0`, Canonical Digest, LSP Phase 1 & Regression Ratchets

- [x] Frozen `DMNIR v1.0` compatibility contract and bit-for-bit Java ↔ Rust canonical-wire SHA-256 parity ([ADR-0027](architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md))
- [x] Pinned official TCK upgraded to **`3,437 / 3,437` (100.00%)** across all 7 execution backends (`24,059 / 24,059` outcomes) with automated TCK ratchet (`tools/verify_tck_ratchet.py`)
- [x] Pure-Java LSP 3.17 language server (`dmn-lsp`) and initial VS Code extension (`editors/vscode`), external consumer verification (`tools/verify_external_consumer.py`), and API/wire compatibility checker

<a id="v120"></a>
## `v1.2.0` — Portable Structured DMNIR, `.decision` Authoring DSL & Standalone Rust

- [x] Authoritative structured Protobuf DMNIR (`dmn-ir-protobuf`, `dmn-ir-codec`, [ADR-0026](architecture/adr/adr-0026-structured-portable-dmnir.md)) and `dmnir -> java` parity
- [x] Artifact-only DMN `1.3` / `1.5` / `1.6` XML synthesis (`DmnIrScalarDmnExporter`) with 100% TCK round-trip parity
- [x] `.decision` authoring DSL (`dmn-frontend-dsl`), canonical formatter, inline `test` blocks, and runnable CLI (`dmn-compiler-*-cli.jar`); see [Authoring DSL guide](dsl.md)
- [x] Standalone zero-JVM Rust backend (`dmn-generator-rust`) passing 100% of pinned official TCK cases

<a id="v110"></a>
## `v1.1.0` — Spark SQL & gRPC Backends

- [x] Native Pure-CTE Spark SQL backend (`dmn-generator-sparksql`) passing 100% of pinned official TCK cases with `0` fallback
- [x] Generic and model-specific typed Protobuf / gRPC adapters (`dmn-grpc`) passing 100% of pinned official TCK cases over real HTTP/2

<a id="v100"></a>
## `v1.0.0` — Compiler Foundation, 100% Java TCK & Static Optimizer

- [x] Namespace-aware VTD-XML DMN reader/writer (`dmn-frontend-xml`), ANTLR4 FEEL parser (`dmn-feel-parser`), unified semantic analysis (`dmn-semantic-analysis`), immutable Runtime IR (`dmn-runtime-ir`), process-local interpreter (`dmn-runtime`), static optimizer (`dmn-optimizer`), and zero-reflection Java generator (`dmn-generator-java`)
- [x] Full OMG DMN TCK CL2/CL3 conformance for `DmnInterpreter` and `dmn-generator-java` (initially `3,391/3,391`, later ratcheted to `3,437/3,437`)
- [x] Default-deny `ExternalJavaPolicy` and typed comparator dispatch (`HARD-01`, `HARD-03`)
- [x] Initial JMH benchmark suite (`dmn-benchmarks`), multi-file `dmn-models`, and Maven Central publication under `io.finmsg.dmn`
