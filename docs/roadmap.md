# Roadmap

Last reviewed: 2026-12-08

<!-- generated-toc:start -->
## Table of contents

- [Completed releases (`v1.0.0` – `v1.4.0`)](#contents-section-1)
- [Active release: `v1.5.0`](#contents-section-2)
- [Deferred (`v1.6.0+`)](#contents-section-3)
<!-- generated-toc:end -->

<a id="contents-section-1"></a>
## Completed releases (`v1.0.0` – `v1.4.0`)

### `v1.0.0` — Compiler Foundation, 100% Java TCK & Static Optimizer
- [x] Namespace-aware VTD-XML DMN reader/writer (`dmn-frontend-xml`), ANTLR4 FEEL parser (`dmn-feel-parser`), unified semantic analysis (`dmn-semantic-analysis`), immutable Runtime IR (`dmn-runtime-ir`), process-local interpreter (`dmn-runtime`), static optimizer (`dmn-optimizer`), and zero-reflection Java generator (`dmn-generator-java`)
- [x] Full OMG DMN TCK CL2/CL3 conformance for `DmnInterpreter` and `dmn-generator-java` (initially `3,391/3,391`, later ratcheted to `3,437/3,437`)
- [x] Default-deny `ExternalJavaPolicy` and typed comparator dispatch (`HARD-01`, `HARD-03`)
- [x] Initial JMH benchmark suite (`dmn-benchmarks`), multi-file `dmn-models`, and Maven Central publication under `io.finmsg.dmn`

### `v1.1.0` — Spark SQL & gRPC Backends
- [x] Native Pure-CTE Spark SQL backend (`dmn-generator-sparksql`) passing 100% of pinned official TCK cases with `0` fallback
- [x] Generic and model-specific typed Protobuf / gRPC adapters (`dmn-grpc`) passing 100% of pinned official TCK cases over real HTTP/2

### `v1.2.0` — Portable Structured DMNIR, `.decision` Authoring DSL & Standalone Rust
- [x] Authoritative structured Protobuf DMNIR (`dmn-ir-protobuf`, `dmn-ir-codec`, [ADR-0026](architecture/adr/adr-0026-structured-portable-dmnir.md)) and `dmnir -> java` parity
- [x] Artifact-only DMN `1.3` / `1.5` / `1.6` XML synthesis (`DmnIrScalarDmnExporter`) with 100% TCK round-trip parity
- [x] `.decision` authoring DSL (`dmn-frontend-dsl`), canonical formatter, inline `test` blocks, and runnable CLI (`dmn-compiler-*-cli.jar`); see [Authoring DSL guide](dsl.md)
- [x] Standalone zero-JVM Rust backend (`dmn-generator-rust`) passing 100% of pinned official TCK cases

### `v1.3.0` — `DMNIR v1.0`, Canonical Digest, LSP Phase 1 & Regression Ratchets
- [x] Frozen `DMNIR v1.0` compatibility contract and bit-for-bit Java ↔ Rust canonical-wire SHA-256 parity ([ADR-0027](architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md))
- [x] Pinned official TCK upgraded to **`3,437 / 3,437` (100.00%)** across all 7 execution backends (`24,059 / 24,059` outcomes) with automated TCK ratchet (`tools/verify_tck_ratchet.py`)
- [x] Pure-Java LSP 3.17 language server (`dmn-lsp`) and initial VS Code extension (`editors/vscode`), external consumer verification (`tools/verify_external_consumer.py`), and API/wire compatibility checker

### `v1.4.0` — Multi-Backend Performance, Arrow FFI, LSP Phase 2, GraalVM `dmnc` CLI & Hardening
- [x] **Generated Java (`JAVA-OPT-01` + `JAVA-OPT-02`):** Hoisted `RuntimeType` and `BigDecimal` pools, demand-driven sub-DAG entrypoints, zero-allocation `COLLECT` accumulators, and unboxed scalar fast paths (`13.70M` Small / `3.44M` Medium / `209.5k` Big ops/s in forked JMH)
- [x] **Standalone Rust (`RUST-OPT-01`..`03`) & Zero-Copy Arrow FFI:** Native `Copy` `pub mod typed` structs, Möller-Granlund 2-by-1 division, static `i64` decision tables, `evaluate_batch` slices, and zero-dependency Apache Arrow C Data Interface (`pub mod arrow_ffi`)
- [x] **Pure-CTE Spark SQL 4.2.0** batch (`946k` S / `358k` M / `52k` Big rows/s, `0` UDFs) & Structured Streaming integration tests
- [x] **`dmn-lsp` Phase 2 & VS Code Extension:** Hover, cross-file go-to-definition, read-only DRG preview (`dmn/drgGraph`), compile/export commands, and self-contained VSIX packaging
- [x] **GraalVM Native Image & `dmnc` CLI:** Reachability metadata (`META-INF/native-image/`), `native-cli` Maven profile, and 3-OS CI workflow (`.github/workflows/native-cli.yml`)
- [x] **Hardening (`R14-06`):** `FEEL-FUZZ-CI`, 16-thread multi-backend concurrency & `ExternalJavaPolicy` isolation test, calibrated JaCoCo coverage floors (`tools/verify_coverage_floors.py`), and `HARD-02` closure
- [x] **Release 1.5 capability & topology decision gate:** [ADR-0028](architecture/adr/adr-0028-release-1-5-capability-and-topology-decision.md) (keep single monorepo)

---

<a id="contents-section-2"></a>
## Active release: `v1.5.0`

Governed by [ADR-0028](architecture/adr/adr-0028-release-1-5-capability-and-topology-decision.md) and tracked in `prompts/details/release-1.5-work-package.md` (`feature/prep-rel-v1.5`):

- [x] **`R15-01` (`IDEA-014` Phase 1):** Bounded workspace-sandboxed MCP server (`dmn-lsp-*-server.jar --mcp --workspace <dir>`) + composable pattern catalog seed (`examples/pattern-catalog/`)
- [x] **`R15-02` (`IDEA-005` MVP):** Decision Scenario Synthesizer (`DmnScenarioSynthesizer`), CLI `synthesize`, and `dmn_synthesize_scenarios` MCP tool
- [x] **`R15-03` (`IDEA-010`):** Zero-dependency WebAssembly (`--target wasm` / `wasm32-unknown-unknown`) via `dmn-generator-rust` (`pub mod wasm_abi`, `dmn_wasm_host.mjs`, `61,738`-byte `.wasm` verified in Node.js)
- [x] **`R15-04a` (`IDEA-011`):** Apache Flink SQL backend achieving **100% OMG DMN TCK compliance (`3,437 / 3,437` native, `0` fallback)**
- [x] **`R15-04b` (`IDEA-021` Phase 2):** `dmn-grpc-native` lightweight GraalVM Native Image gRPC sidecar
- [x] **`R15-05`:** Elaborated library & pattern-catalog examples (multi-file `.decision` compositions, Java/Rust/Wasm consumption, automated tests)
- [x] **`R15-06`:** Dedicated [WebAssembly usage guide](guides/webassembly-guide.md), full documentation actualization, outdated slice removal, and benchmark claim tightening
- [x] **`R15-08`:** MCP server hardening & protocol upgrades (`toRealPath()` sandbox fix, `workspaceRoot` imports, `System.out` guard, structured parse diagnostics, protocol/annotations/`structuredContent`, `dmn_evaluate`, resources & prompts)
- [x] **`R15-09`:** `.decision` Authoring DSL fixes (`?` unary-test lexer token, Unicode identifiers, UTF-8 BOM stripping, quoted output column `formatName()` round-trip, `BUILTIN_TYPE_RANGE` & `DSL-UNKNOWN-IMPORT`)
- [x] **`R15-10`:** LSP & VS Code plugin fixes & capabilities (`CompletionItemKind` icon fix, `documentSymbol` + `codeLens`, `rootUri` + cross-file dependent diagnostics, last-good AST mid-file completions, `dmn.jvmArgs`/`dmn.serverBinary`, `dmn.restartServer`, Test Explorer `request.include` + pruning, TextMate grammar fixes)
- [x] **`R15-11`:** GraalVM Native Image upgrades (native `dmn-lsp` LSP+MCP metadata/profile/CI job, `-march=compatibility`, `synthesize`/XML agent tracing, complete CI `paths:` triggers, `concurrency:` cancellation, `-T 1C` builds)
- [x] **`R15-12`:** CLI (`dmnc`) UX, diagnostics & doc alignment (`--version`, per-subcommand `--help`, `--format=json`, `-I/--import-path`, flexible flag ordering, `check --strict` + warnings, `format --check`, `inspect`, `DmnIrProductionException` spans, `user-manual.md` alignment)
- [x] **`R15-13`:** Spark SQL benchmark methodology hardening & plan/partition sweep (parameterized `local[N]` & partitions, median/min/max & planning vs. execution split, zero-`Exchange` plan assertion, fail-fast + diverse seeded inputs + row-count parity)
- [ ] **`R15-07`:** Hardened Release `1.5.0` signoff gates (real generated-Java GraalVM native consumer proof in CI, 3-OS/ARM64 `dmnc`/`dmn-lsp`/`dmn-grpc-native` + version-matched `1.5.0` VSIX attached to GitHub Release, `verify_api_and_wire_compat.py` on final `1.5.0` JARs, all CI green before tagging)

---

<a id="contents-section-3"></a>
## Deferred (`v1.6.0+`)

Per [ADR-0028](architecture/adr/adr-0028-release-1-5-capability-and-topology-decision.md):
- Azure KQL (`IDEA-012`), native Go/C++ generators, DMN 1.6 `kind="ONNX"` (`IDEA-018`), OR-Tools policy/routing optimization (`IDEA-002`/`IDEA-013`), Payment Sanctions Triage (`IDEA-019`), SHACL-to-DMN (`IDEA-020`), Stateless Decision Flow Level 2 (`IDEA-008`), C-ABI `libdmnruntime.so` (`IDEA-021` Phase 4), and repository split (`IDEA-017` — `NO-GO` through `1.5.0`).
