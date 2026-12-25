# Glossary [NORMATIVE]

Accepted design decisions are indexed in the
[ADR guide](architecture/adr/generall-adr.md); they are not duplicated here. Module dependency
rules are defined by [Chapter 7](architecture/chapters/07-Maven%20Modules.md) and contributor
conventions by the [style guide](dev/style.md).

<a id="contents-section-1"></a>
## Terms and definitions

<a id="contents-section-2"></a>
### Purpose

This glossary defines the terminology used throughout the DMN Compiler Toolkit across compiler internals, Java & Rust performance tuning, data & streaming backends (Apache Spark SQL, Apache Flink SQL, Microsoft KQL, Apache Kafka Streams), formal verification (Google OR-Tools CP-SAT), and developer/AI tooling (LSP server, MCP server, VS Code & Antigravity plugins).

The definitions are normative for this project and may differ from informal usage in compiler literature.

---

<a id="contents-section-3"></a>
### A

#### Abstract Syntax Tree (AST)

A tree representation of a parsed FEEL expression. The AST represents the syntactic structure of an expression while removing concrete grammar syntax.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Plus["Binary(+)"] --> A["Variable(a)"]
    Plus --> Mult["Binary(*)"]
    Mult --> B["Variable(b)"]
    Mult --> C["Variable(c)"]
```

#### Antigravity Plugin (`editors/mcp-app/plugin-template/`)

A ready-to-install Antigravity plugin bundle (`plugin.json` + `mcp_config.json`) that connects `dmn-lsp --mcp` and the embedded **DMN Workbench MCP App** (`ui://dmn/workbench.html`) into Antigravity chat, the side pane, and the full-page sidebar. See [MCP Server & Workbench Tutorial](guides/mcp-server-tutorial.md).

#### Apache Arrow C Data Interface FFI (`pub mod arrow_ffi`)

Zero-dependency columnar ABI emitted by `dmn-generator-rust` (`ArrowSchema`, `ArrowArray`) enabling zero-copy batch evaluation of DMN models from Python (PyArrow / Polars), DuckDB, Apache Spark, and JDK 25 Project Panama FFM.

#### Apache Flink SQL Backend (`dmn-generator-flinksql`)

Pure-CTE and append-only streaming enrichment SQL generator targeting Apache Flink (`3,439 / 3,439` native OMG DMN TCK passes, `0` UDF fallback). Supports `SqlCteOptimizer`, `SqlRangeTreeOptimizer`, compact 64-bit unboxed `DECIMAL(18, s)` via `SqlNumericNarrowing`, schema DDL generation, and `FlinkSqlTargetArtifactProvider` SPI. See [Apache Flink SQL Guide](guides/flink-sql-developer-guide.md).

#### Apache Kafka Streams Integration (`dmn-integration-kafka-streams`)

In-process `FixedKeyProcessorSupplier` (`DmnKafkaStreamsTopology`, [ADR-0022](architecture/adr/adr-0022-kafka-streams-integration-and-outcome-contract.md)) for Apache Kafka Streams `4.x` (`3,439 / 3,439` TCK passes). Supports pluggable execution runtimes (Generated Java, atomic hot-reload `DmnRuntime`, Chicory WebAssembly, Linux Panama FFM Rust `cdylib`), lossless JSON/Protobuf/Avro serde, `dmn.outcome/1` headers, and DLQ/tombstone routing. See [Apache Kafka Streams Guide](guides/kafka-streams-developer-guide.md).

#### Apache Spark SQL Backend (`dmn-generator-sparksql`)

Pure-CTE SQL generator targeting Apache Spark `4.x` and Databricks SQL (`3,439 / 3,439` native OMG DMN TCK passes, `0` UDF fallback). Uses `SqlCteOptimizer` (CSE + Janino stage splitting) and `SqlRangeTreeOptimizer` for batch and Structured Streaming workloads, exposed via `SparkSqlTargetArtifactProvider` SPI. See [Apache Spark SQL Guide](guides/spark-sql-developer-guide.md).

---

<a id="contents-section-4"></a>
### B

#### Backend

A component that transforms the Runtime IR or Portable DMNIR `v1.0` into an executable target.

Supported backends (10 TCK-verified targets + WebAssembly):

* **Java:** `dmn-runtime` interpreter, `dmn-generator-java`, portable DMNIR → Java
* **Standalone Rust:** `dmn-generator-rust` (zero external crates, `pub mod typed`, `arrow_ffi`, Panama FFM `cdylib`)
* **WebAssembly:** `wasm32-unknown-unknown` (`--target wasm`, frozen `wasm_abi` v1)
* **Apache Spark SQL:** `dmn-generator-sparksql` (pure CTE)
* **Apache Flink SQL:** `dmn-generator-flinksql` (pure CTE & streaming enrichment)
* **Microsoft KQL:** `dmn-generator-kql` (ADX, Fabric Eventhouse, Microsoft Sentinel)
* **Apache Kafka Streams `4.x`:** `dmn-integration-kafka-streams` (pluggable runtimes)
* **gRPC:** `dmn-grpc` (generic & typed Netty HTTP/2 + GraalVM native sidecar)

#### BKM (Business Knowledge Model)

A reusable decision logic component defined by the DMN specification. A BKM behaves like a pure parameterized function and may be invoked locally or across imported `.decision` / `.dmn` files.

#### Boxed-to-Primitive Specialization (`JAVA-OPT-01/02`)

Java code-generation optimizations in `dmn-generator-java` that eliminate heap `BigDecimal` and `Object` boxing on hot scalar paths, hoist immutable constants and rule arrays to `static final` fields, inline simple comparisons, and avoid reflection ([ADR-0013](architecture/adr/adr-0013-no-reflection-in-generated-code.md)) — sustaining `13.70M ops/s` (Small), `3.44M ops/s` (Medium), and `209.5k ops/s` (Big OMG Ch. 11) in JMH.

---

<a id="contents-section-5"></a>
### C

#### Canonical Representation

The authoritative internal representation used by the compiler. For this project, the **Semantic Model** (Protobuf `Definitions`) is the canonical representation of a DMN model.

#### Code Generation

The compiler stage that converts Runtime IR (or Portable DMNIR `v1.0`) into executable target source code or query artifacts (Java, Rust, WebAssembly, Spark SQL, Flink SQL, Microsoft KQL, gRPC).

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    ir["Runtime IR / DMNIR v1.0"] --> targets["Java / Rust / WASM / Spark SQL / Flink SQL / KQL"]
```

#### CodeLens (`✓ Prove Table Health` / `▶ Run Test`)

Inline actionable links surfaced by `dmn-lsp` above `.decision` decision tables and `test "..."` blocks in VS Code, enabling 1-click inline test execution and formal OR-Tools CP-SAT table-health verification with 1-click witness test insertion.

#### ColumnDomainEncoder (Coordinate Compression)

Exact domain discretization inside `dmn-verifier-ortools` that partitions infinite `BigDecimal`, string, and boolean FEEL input domains into finite elementary intervals (`(-∞, b₁)`, `b₁`, `(b₁, b₂)`, …), enabling mathematically sound and complete CP-SAT proofs over decision tables.

#### Common Subexpression Elimination (`SqlCteOptimizer`)

Shared `dmn-runtime-ir` SQL optimizer (`SQL-OPT-01`) that factors repeated subexpressions into intermediate CTE columns (with guards for lambdas, subqueries, tuples, and throwing ops) and partitions large CTE expressions into ~12 KB stages to stay well under Spark and Flink Janino 64 KB bytecode limits.

#### Compilation

The complete deterministic transformation from DMN XML or `.decision` DSL into validated Semantic Model, Runtime IR, Portable DMNIR, or native target code.

#### Compiler Facade (`DmnCompiler`)

The public one-call compiler orchestration API that loads single or multi-file model graphs, runs XML/DSL parsing, FEEL parsing, semantic analysis, optimization, and lowers into `DmnCompiledModel`.

#### Compiler Pass

An isolated transformation or analysis step within the compiler with a single responsibility (e.g., Type Resolution, Constant Folding, Rule Pruning, Runtime IR Lowering).

#### Compiler Pipeline

The ordered sequence of compiler passes executed during compilation.

#### Constant Folding

An optimization that evaluates constant FEEL expressions during compilation (e.g., `10 + 20` → `30`), reducing runtime work across Java, Rust, Spark SQL, Flink SQL, and KQL backends.

#### Counterfactual Solving (`dmnc counterfactual --solver cp-sat`)

Searching for the minimal input modification that flips a decision's output to a desired target value while locking `--immutable` fields. Available in fast heuristic mode (`dmn-compiler`) and mathematically L0+L1 optimal multi-decision CP-SAT mode (`dmn-verifier-ortools`), with every solution self-verified on `DmnRuntime`.

#### CP-SAT (Constraint Programming — Satisfiability)

Google OR-Tools' hybrid constraint-programming and SAT/MIP solver (`com.google.ortools:ortools-java:9.14.6206`), powering formal decision-table health proofs, optimal counterfactuals, 100%-coverage DRG witness synthesis, and fraud threshold calibration in `dmn-verifier-ortools`.

---

<a id="contents-section-6"></a>
### D

#### `.decision` Authoring DSL

Concise, Git-friendly textual DMN syntax (`dmn-frontend-dsl`, ANTLR4 `DecisionDsl.g4`) that lowers into the exact same DMN 1.6 `Definitions` Protobuf model as `dmn-frontend-xml` and supports inline `test "..." { given ... expect ... }` blocks and comment-preserving canonical formatting. See [Authoring DSL](dsl.md).

#### Decision

A unit of executable business logic defined by DMN (expression, decision table, context, or invocation).

#### Decision Graph / DRG (Decision Requirements Graph)

The directed dependency graph connecting decisions, input data, Business Knowledge Models (BKMs), and imported models.

#### Decision Table

A tabular representation of business rules consisting of input columns, output columns, ordered rules, and a hit policy (`UNIQUE`, `FIRST`, `PRIORITY`, `ANY`, `COLLECT`, `RULE ORDER`, `OUTPUT ORDER`).

#### `Decimal128` / `Coeff` (Zero-Crate Rust Tuning)

Exact 34-digit IEEE-754 decimal arithmetic (`Coeff`) emitted inline into generated standalone Rust crates (`dmn-generator-rust`) with zero external Cargo dependencies, eliminating `BigDecimal` GC overhead and sustaining `68.99M–263.2M ops/s` in native Rust benchmarks.

#### Diagnostic

A structured message produced during compilation with severity (`Error`, `Warning`, `Information`, `Hint`), compiler phase, machine code, and exact source location span.

#### `dmnc` (GraalVM Native CLI)

Standalone zero-JDK executable compiled from `dmn-compiler` via GraalVM `native-image` (`-Pnative-cli`), verified across 11 subcommands (`check`, `format`, `test`, `compile`, `export`, `synthesize`, `init --target ...`, `lint`, `diff`, `counterfactual`, exit codes) on Linux, macOS, and Windows. See [GraalVM Native Guide](guides/graalvm-native-guide.md).

#### DSL (Domain-Specific Language)

A focused textual language tailored to a specific problem domain. In the DMN Compiler Toolkit, the **`.decision` Authoring DSL** (`dmn-frontend-dsl`) provides a concise, Git-diffable alternative to DMN XML with full 1:1 semantic parity, inline `test "..."` blocks, and comment-preserving formatting. See [Authoring DSL](dsl.md).

#### DMNIR (`v1.0`)

Portable DMN Intermediate Representation (`dmn-ir-protobuf`, `dmn-ir-codec`, [ADR-0026](architecture/adr/adr-0026-structured-portable-dmnir.md), [ADR-0027](architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)): a stable Protobuf wire format with canonical-wire SHA-256 parity across Java, Rust, WebAssembly, and lossless DMN `1.3` / `1.5` / `1.6` XML export.

#### DMN Workbench MCP App (`ui://dmn/workbench.html`)

Embedded, CSP-safe interactive webview UI (`editors/mcp-app`, verified in Playwright Chromium E2E) served by `dmn-lsp --mcp` with an interactive DRG viewer, live evaluator + rule trace, diagnostics/tests, policy replay diff, `.dmn`/`.dmnir` converter, and live **KQL / SQL Preview** tab.

#### DRG Witness Synthesis (`DmnOrToolsDrgWitnessSynthesizer`)

Multi-decision CP-SAT witness generator in `dmn-verifier-ortools` that computes concrete root inputs achieving `100%` live-rule coverage across chained DRG decision tables.

---

<a id="contents-section-7"></a>
### E

#### Execution Graph

The optimized runtime dependency graph stored inside Runtime IR. Unlike the DRG, it contains only executable runtime slots and topological ordering.

#### Extension Point

A stable interface or `ServiceLoader` SPI intended for modular compiler/verifier/backend extensions without introducing circular dependencies.

#### External Java Policy (`ExternalJavaPolicy`)

Security boundary in `dmn-runtime` controlling reflective calls from DMN external Java BKMs. Defaults to `ExternalJavaPolicy.denyAll()` across runtime, gRPC sidecars, SQL/KQL backends, and GraalVM native images.

---

<a id="contents-section-8"></a>
### F

#### FEEL

Friendly Enough Expression Language — the expression and unary-test language defined by the OMG DMN specification.

#### FEEL AST

The immutable Abstract Syntax Tree produced by `dmn-feel-parser` from FEEL expressions.

#### FFI (Foreign Function Interface)

A cross-language binary calling boundary allowing one runtime to invoke compiled functions in another language without serialization overhead or network hops. The toolkit uses FFI in two places: **Apache Arrow C Data Interface (`pub mod arrow_ffi`)** for zero-copy columnar batches from Python/DuckDB/Spark, and **JDK 25 Project Panama FFM (`--target cdylib`)** to call standalone Rust `.so`/`.dylib`/`.dll` decision libraries directly from Java and Kafka Streams.

#### `FixedKeyProcessorSupplier` (Kafka Streams)

In-process Kafka Streams `4.x` processor API used by `dmn-integration-kafka-streams` to enrich streaming records with zero network hops and preserved partition keys.

#### Flink Compact Decimal (`DECIMAL(18, s)` / `SqlNumericNarrowing`)

Static range and scale inference (`SQL-OPT-02`) that safely narrows `DECIMAL(38, 10)` to 64-bit unboxed `DECIMAL(18, s)` in Apache Flink SQL (`DmnFlinkSqlGeneratorOptions.autoCompactDecimal`), storing `DecimalData` in primitive `long` registers for up to `2.05×` throughput gain.

#### Fraud Threshold Calibration (`DmnFraudThresholdOptimizer`)

Applied CP-SAT optimizer (`dmn_calibrate_thresholds` MCP tool) that tunes numeric DMN thresholds over labeled historical transactions to minimize false positives under a hard regulatory recall constraint, emitting a `DmnRuntime`-verified `.decision` model.

#### Frontend

A compiler component responsible for ingesting source artifacts (`dmn-frontend-xml` for DMN `1.3`/`1.5`/`1.6` XML via VTD-XML, `dmn-frontend-dsl` for `.decision` DSL via ANTLR4).

---

<a id="contents-section-8b"></a>
### G

#### GraalVM Native Image (`-Pnative-cli`)

Ahead-of-time compilation of Java bytecode into a standalone native binary (`dmnc` / `dmnc.exe`, `dmn-grpc-native`) using packaged `META-INF/native-image/` reachability metadata with `--no-fallback` and zero host JDK requirement.

#### gRPC Adapter (`dmn-grpc` / `dmn-grpc-native`)

Generic and typed Netty HTTP/2 gRPC decision evaluation services (`3,439 / 3,439` TCK verified) plus a zero-JDK GraalVM native sidecar (`dmn-grpc-native`).

---

<a id="contents-section-8c"></a>
### H

#### Hit Policy

DMN decision-table aggregation rule determining how matching rules combine: single-hit (`UNIQUE`, `FIRST`, `PRIORITY`, `ANY`) and multi-hit (`COLLECT`, `COLLECT SUM|MIN|MAX|COUNT`, `RULE ORDER`, `OUTPUT ORDER`).

#### Hot-Reload Runtime (Kafka Streams)

Atomic model-swap capability in `dmn-integration-kafka-streams` allowing live `DmnCompiledModel` updates inside a running Kafka Streams topology without restarting consumers.

---

<a id="contents-section-9"></a>
### I

#### Immutable

An object whose state cannot change after creation. The Semantic Model, FEEL AST, and Runtime IR are all strictly immutable, ensuring thread-safe 16-thread concurrent evaluation.

#### `in (...)` Vectorized Hash-Set Lowering (KQL)

Microsoft KQL optimization (`SQL-OPT-02`) that compiles multi-value FEEL disjunctions (e.g., `"US", "CA", "MX", "GB", ...`) into Kusto's vectorized `in (...)` / `!in (...)` hash-set operators instead of chained `or` comparisons.

#### Intermediate Representation (IR)

A representation used internally by the compiler between stages (Semantic Model, FEEL AST, Runtime IR, Portable DMNIR `v1.0`).

#### ISV (Independent Software Vendor)

An organization developing software platforms (e.g., Core Banking, payment orchestration, TMS, or AML/fraud platforms) that embed the DMN Compiler Toolkit.

---

<a id="contents-section-10"></a>
### J

#### Janino Stage Partitioning (`SqlCteOptimizer`)

Automatic splitting of oversized SQL CTE expressions into ~12 KB sequential stages so Apache Spark SQL and Apache Flink SQL never exceed Janino's 64 KB JVM method-size codegen limit on complex OMG Ch. 11 models.

#### Java Generator (`dmn-generator-java`)

Backend emitting zero-reflection, JIT-friendly Java source classes from Runtime IR (`3,439 / 3,439` TCK parity).

#### Java Tuning (`JAVA-OPT-01/02`)

JVM throughput optimizations in `dmn-generator-java` and `dmn-runtime`: primitive specialization, `static final` constant hoisting, zero-overhead-when-disabled rule tracing (`evaluateWithTrace`), and lock-free immutable execution plans.

#### JMH (Java Microbenchmark Harness)

Standard OpenJDK benchmarking harness used to track Small, Medium, and Big OMG Ch. 11 throughput regressions against `docs/assets/jmh-baseline-1.3.json`.

---

<a id="contents-section-10b"></a>
### K

#### Kafka Streams Outcome Contract (`dmn.outcome/1`)

Structured metadata and exit-code/header schema shared by `dmnc` CLI and `dmn-integration-kafka-streams` for deterministic auditability, error classification, and DLQ routing.

#### KQL (Microsoft Kusto Query Language — `dmn-generator-kql`)

Zero-Azure-SDK pure KQL backend ([ADR-0029](architecture/adr/adr-0029-microsoft-kql-backend.md)) targeting Azure Data Explorer (ADX), Microsoft Fabric Eventhouse, and Microsoft Sentinel. Achieves `3,439 / 3,439` (`100%`) native TCK lowering with exact 128-bit `decimal(...)`, tabular & `.create-or-alter function` output modes, balanced `iff(...)` range trees, and `KqlTargetArtifactProvider` SPI. See [Microsoft KQL Guide](guides/kql-developer-guide.md).

#### Kustainer

Official Microsoft Kusto Emulator Docker container (`mcr.microsoft.com/azuredataexplorer/kustainer-linux`) used in CI (`DmnKqlKustainerParityTest` and `DmnKqlKustainerBenchmarkTest`) to verify live KQL execution parity against `DmnRuntime`.

---

<a id="contents-section-11"></a>
### L

#### Live Target Preview (`dmn/previewTarget` & `dmn_preview_target`)

Real-time side-by-side preview of generated **Microsoft KQL**, **Apache Spark SQL**, or **Apache Flink SQL** plus `DmnTargetPreflight` compatibility, powered by `DmnTargetArtifactProvider` SPI in VS Code (`dmn.previewTargetCode`) and the DMN Workbench MCP App (`KQL / SQL Preview` tab).

#### Lowering

Transforming a high-level representation into a lower-level execution-oriented representation (e.g., Semantic Model → Runtime IR → Pure-CTE SQL / KQL / Rust).

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    semantic["Semantic Model"] --> ir["Runtime IR"]
```

#### LSP Server (`dmn-lsp`, LSP 3.17)

Pure-Java, zero-external-LSP-framework Language Server (`dmn-lsp-*-server.jar`) communicating over stdio `Content-Length` JSON-RPC 2.0. Provides live diagnostics over unsaved buffers (`OverlayDmnModelResolver`), comment-preserving formatting, hover, cross-file go-to-definition, `signatureHelp`, `references`, safe `rename`, `codeAction` quick fixes, DRG preview (`dmn/drgGraph`), live KQL/SQL preview (`dmn/previewTarget`), and CP-SAT proofs (`dmn/proveTableHealth`). See [LSP & VS Code Guide](guides/lsp-and-vscode-guide.md).

---

<a id="contents-section-12"></a>
### M

#### MCP Server (`dmn-lsp --mcp`)

Workspace-sandboxed **Model Context Protocol (`2025-03-26`)** stdio server embedded in `dmn-lsp-*-server.jar`. Exposes **17 golden-contract-locked tools** (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_evaluate`, `dmn_diff_policy`, `dmn_drg_graph`, `dmn_compile_dmnir`, `dmn_export_dmn_xml`, `dmn_synthesize_scenarios`, `dmn_convert_to_decision`, `dmn_list_models`, `dmn_prove_table_health`, `dmn_calibrate_thresholds`, `dmn_preview_target`, `dmn_counterfactual`, `dmn_import_kql`, `dmn_workbench`), read-only by default with strict `SANDBOX_VIOLATION` path containment. See [MCP Server & Workbench Tutorial](guides/mcp-server-tutorial.md).

#### Model Validator

A compiler component performing structural validation before semantic analysis.

#### Multi-Target Scaffolding (`dmnc init --target ...`)

CLI project generator (`DmnProjectScaffolder`) bootstrapping runnable starter projects, fixtures, and `dmn-build.json` profiles for `dmnir`, `kafka`, `spark`, `flink`, `kql`, `rust`, and `wasm`.

---

<a id="contents-section-13"></a>
### O

#### Optimization

A semantics-preserving compiler transformation improving runtime throughput or artifact size (Constant Folding, Algebraic Simplification, Rule Pruning, CTE CSE, Balanced Range-Tree Lowering, Numeric Narrowing).

#### OR-Tools Formal Verifier (`dmn-verifier-ortools`)

Optional 20th Maven module ([ADR-0030](architecture/adr/adr-0030-ortools-cpsat-formal-verifier.md)) powered by Google OR-Tools CP-SAT (`ortools-java:9.14.6206`), integrated into `dmnc`, `dmn-lsp`, and `dmn-lsp --mcp` strictly via `ServiceLoader` SPIs with zero compile impact on `dmn-runtime` or `dmn-compiler`. See [Formal Verification Guide](guides/ortools-formal-verification-guide.md).

#### `OverlayDmnModelResolver`

In-memory `DmnModelResolver` inside `dmn-lsp` that resolves unsaved editor buffers before falling back to disk, enabling instantaneous cross-file diagnostics when editing imported `.decision` BKM libraries without saving.

---

<a id="contents-section-14"></a>
### P

#### Panama FFM `cdylib` (`dmn-generator-rust --target cdylib`)

Native shared library (`.so` / `.dylib` / `.dll`) exporting 64-bit pointer-safe C-ABI functions (`dmn_ffm_alloc`, `dmn_ffm_dealloc`, `dmn_ffm_eval_json`) invoked directly from JDK 25 Foreign Function & Memory API in Kafka Streams and JVM services ([ADR-0023](architecture/adr/adr-0023-kafka-streams-pluggable-execution-runtimes.md)).

#### Pass / Pass Manager

An isolated compiler pass and the scheduler that executes passes in deterministic order.

#### Pipeline

The ordered sequence of compiler stages from source ingestion to target emission.

#### Plugins (VS Code `.vsix` & Antigravity MCP Plugin)

First-class editor and AI-IDE integrations backed by the single authoritative `dmn-lsp` compiler server: the **VS Code Extension** (`editors/vscode`, packaged as `dmn-decision-dsl-*.vsix`) and the **Antigravity MCP Plugin** (`editors/mcp-app/plugin-template/`, hosting `ui://dmn/workbench.html`).

#### Policy Replay Diff (`dmn_diff_policy` / `dmnc diff`)

FEEL-aware comparison of two policy versions (`v1` vs `v2`) over a bounded `fixture/v1` dataset, reporting output changes, trace-only rule changes, and evaluation errors separately (with `--format pr-md` Markdown PR review cards).

#### Protobuf

Protocol Buffers — the schema language used for both the internal Semantic Model (`dmn-protobuf`) and the portable `DMNIR v1.0` wire contract (`dmn-ir-protobuf`).

#### Pure-CTE SQL Lowering

Compiling DMN decision graphs into standard SQL `WITH cte_N AS (...)` expressions requiring **zero** engine-specific UDFs, enabling full query-optimizer pushdown and vectorization in Apache Spark SQL and Apache Flink SQL.

---

<a id="contents-section-15"></a>
### R

#### Range-Tree Lowering (`SqlRangeTreeOptimizer`)

Shared `dmn-runtime-ir` optimizer (`SQL-OPT-02`) that compiles `>= 16`-rule monotonic numeric decision tables into $O(\log N)$ balanced binary `CASE` / `iff` trees across Spark SQL, Flink SQL, and Microsoft KQL.

#### Reference Resolution

The compiler process connecting symbolic DMN/FEEL references (inputs, decisions, BKMs, imported aliases, record fields) to their resolved declarations.

#### Runtime (`dmn-runtime`)

The zero-XML, zero-FEEL-parsing JVM execution engine evaluating compiled Runtime IR models with optional `evaluateWithTrace(...)` rule tracing.

#### Runtime IR (`dmn-runtime-ir`)

Compact, immutable, slot-indexed execution intermediate representation consumed by `dmn-runtime` and all code generators (Java, Spark SQL, Flink SQL, KQL, DMNIR).

#### Rust Tuning (`dmn-generator-rust`)

Ahead-of-time Rust performance techniques: zero external Cargo crates, inline `Coeff` `Decimal128` arithmetic, zero-allocation `pub mod typed` structs, `opt-level = "z"` / `lto = "thin"` / `panic = "abort"` for compact `.wasm` binaries (~60–73 KB), and zero-copy `arrow_ffi` columnar batches. See [Standalone Rust Guide](guides/rust-generator-guide.md).

---

<a id="contents-section-16"></a>
### S

#### Sandbox Violation (`SANDBOX_VIOLATION`)

Structured MCP error returned by `dmn-lsp --mcp` whenever a tool argument attempts path traversal (`..`) or symlink escape outside the configured `--workspace` root.

#### Semantic Analysis

Compiler phase verifying type correctness, reference resolution, hit-policy validity, and acyclic DRG dependencies.

#### Semantic Model

The compiler's canonical Protobuf representation of DMN semantics, decoupled from XML syntax.

#### ServiceLoader SPI

Standard Java `java.util.ServiceLoader` extension mechanism used throughout the toolkit to keep optional modules strictly decoupled: `DmnTargetArtifactProvider` (KQL, Spark SQL, Flink SQL), `DmnCounterfactualSolverProvider`, `DmnTableHealthVerifierProvider`, and `DmnThresholdCalibratorProvider` (OR-Tools CP-SAT).

#### Shadowed / Dead Rule Proof

Formal CP-SAT proof that a decision-table rule can never fire — either because its conditions are self-contradictory (`UNSATISFIABLE`) or because earlier rules in a `FIRST` / `PRIORITY` table strictly subsume its entire domain (`SHADOWED`).

#### Source Location

Exact file, line, column, and byte/UTF-16 offset span recorded on AST/DSL nodes for compiler diagnostics and IDE navigation.

#### SSI (Standard Settlement Instructions)

Pre-established agreements specifying counterparty account and routing details (e.g., BIC, depository accounts, clearing channels) used to settle financial transactions and evaluate payment routing decision tables.

---

<a id="contents-section-17"></a>
### T

#### Table Health Proof (`DmnTableHealthProof`)

Formal CP-SAT verification report produced by `DmnOrToolsVerifier` covering completeness (gap witnesses), overlap freedom (conflict witnesses), and dead/shadowed rules, along with solve time and runnable `.decision` witness tests.

#### Target Preflight (`DmnTargetPreflight`)

Non-blocking static compatibility check (`java`, `rust`, `wasm`, `sparksql`, `flinksql`, `kql`, `dmnir`) surfacing target-specific warnings (such as unsupported external Java BKMs) in VS Code, `dmnc build`, and `dmn_preview_target`.

#### TCK (Technology Compatibility Kit) Runner (`dmn-tck-runner`)

Conformance harness verifying `3,439 / 3,439` (`100.00%`) official OMG DMN TCK CL2/CL3 test cases across all **11 execution backends** (`37,829 / 37,829` outcomes) with automated CI regression ratchets (`verify_tck_ratchet.py`). See [TCK Conformance](tck-conformance.md).

#### TCO (Total Cost of Ownership)

Comprehensive financial metric capturing direct and indirect costs of acquiring, deploying, operating, licensing, and maintaining decision infrastructure over its lifecycle.

#### Type Inference & Type Resolution

Compiler passes resolving named DMN ItemDefinitions and inferring static FEEL expression types across inputs, decisions, BKMs, records, and collections.

---

<a id="contents-section-17b"></a>
### U

#### UTF-16 Coordinate Index (`SourceLineIndex`)

Line/column mapping in `dmn-lsp` translating UTF-8 source byte offsets into 0-based UTF-16 LSP coordinates so diagnostics, hovers, and go-to-definition highlights remain exact even with multi-line FEEL expressions and non-BMP Unicode characters.

---

<a id="contents-section-18"></a>
### V

#### Validation

Multi-stage structural, syntactic, and semantic verification ensuring a DMN model is well-formed before lowering or execution.

#### VS Code Extension (`dmn-decision-dsl`)

Thin TypeScript LSP client (`editors/vscode`) packaged as `dmn-decision-dsl-*.vsix`, providing `.decision` TextMate highlighting, live diagnostics, formatting, hover, cross-file go-to-definition, Test Explorer, DRG preview, `✓ Prove Table Health` CodeLens, and side-by-side live KQL / Spark SQL / Flink SQL preview (`dmn.previewTargetCode`).

---

<a id="contents-section-18b"></a>
### W

#### WebAssembly Target (`wasm32-unknown-unknown` & Frozen `wasm_abi` v1)

Zero-dependency `cdylib` `.wasm` target emitted by `dmn-generator-rust --target wasm` with a frozen v1 C-ABI (`dmn_abi_version() == 1`, `dmn_alloc`, `dmn_dealloc`, `dmn_schema_json`, `dmn_eval_json`) and `dmn_wasm_host.mjs` for Node.js, browsers, Cloudflare Workers, and polyglot runtimes. See [WebAssembly Guide](guides/webassembly-guide.md).

#### Witness Test Synthesis

Automated generation of concrete input/output `test "..." { given ... expect ... }` blocks covering decision-table rules or exposing CP-SAT gap/overlap counterexamples (`DmnScenarioSynthesizer` & `DmnOrToolsDrgWitnessSynthesizer`).

---

<a id="contents-section-19"></a>
### X

#### XML Frontend (`dmn-frontend-xml`)

Zero-DOM VTD-XML parser reading DMN `1.3`, `1.5`, and `1.6` XML into the canonical Semantic Model. Completely excluded from `dmn-runtime`.

---

<a id="contents-section-20"></a>
### Acronyms

| Acronym  | Meaning                                                            |
| -------- | ------------------------------------------------------------------ |
| ADR      | Architecture Decision Record                                       |
| ADX      | Azure Data Explorer (Kusto / KQL)                                  |
| API      | Application Programming Interface                                  |
| AST      | Abstract Syntax Tree                                               |
| BKM      | Business Knowledge Model                                           |
| CI       | Continuous Integration                                             |
| CLI      | Command Line Interface                                             |
| CP-SAT   | Constraint Programming — Boolean Satisfiability Solver (OR-Tools)  |
| CTE      | Common Table Expression (SQL `WITH ... AS (...)`)                  |
| DLQ      | Dead-Letter Queue (Kafka Streams error routing)                    |
| DMN      | Decision Model and Notation                                        |
| DMNIR    | Portable DMN Intermediate Representation (`v1.0`)                  |
| DRG      | Decision Requirements Graph                                        |
| DSL      | Domain-Specific Language (`.decision` Authoring DSL)               |
| FEEL     | Friendly Enough Expression Language                                |
| FFI      | Foreign Function Interface (Arrow C Data Interface & Panama FFM)   |
| FFM      | Foreign Function & Memory API (JDK 25 Project Panama)              |
| FPR      | False Positive Rate                                                |
| IR       | Intermediate Representation                                        |
| ISV      | Independent Software Vendor                                        |
| JMH      | Java Microbenchmark Harness                                        |
| JVM      | Java Virtual Machine                                               |
| JIT      | Just-In-Time Compiler                                              |
| KQL      | Kusto Query Language (Microsoft ADX / Fabric / Sentinel)           |
| LSP      | Language Server Protocol (`3.17`)                                  |
| MCP      | Model Context Protocol (`2025-03-26`)                              |
| OMG      | Object Management Group                                            |
| POJO     | Plain Old Java Object                                              |
| protobuf | Protocol Buffers                                                   |
| SPI      | Service Provider Interface (`java.util.ServiceLoader`)             |
| SSI      | Standard Settlement Instructions                                   |
| TCK      | Technology Compatibility Kit                                       |
| TCO      | Total Cost of Ownership                                            |
| VSIX     | Visual Studio Code Extension Package                               |
| WASM     | WebAssembly (`wasm32-unknown-unknown`)                             |

---

<a id="contents-section-21"></a>
### Compiler pipeline terminology

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    XML["DMN XML / .decision DSL"] --> Front["XML / DSL Frontend"]
    Front --> Sem["Semantic Model"]
    Sem --> AST["FEEL AST"]
    AST --> Ana["Semantic Analysis"]
    Ana --> Opt["Optimization & OR-Tools Proofs"]
    Opt --> IR["Runtime IR / DMNIR v1.0"]
    IR --> Gen["Code & Query Generators"]
    Gen --> Exec["Java / Rust / WASM / Spark / Flink / KQL / Kafka / gRPC"]
```

---

<a id="contents-section-22"></a>
### Naming conventions

| Term          | Meaning                                                                                       |
| ------------- | --------------------------------------------------------------------------------------------- |
| **Model**     | A high-level representation of DMN semantics (e.g., Semantic Model, Runtime Model).           |
| **IR**        | An intermediate representation optimized for compiler processing or execution.                |
| **Pass**      | A single compiler transformation or analysis step.                                            |
| **Phase**     | A group of related compiler passes (e.g., Semantic Analysis, Optimization).                   |
| **Frontend**  | Components that ingest and parse source artifacts.                                            |
| **Backend**   | Components that generate executable artifacts from the Runtime IR or DMNIR.                   |
| **Runtime**   | Components responsible only for executing compiled models.                                    |
| **Generator** | A backend that emits code or query artifacts for a specific target language or platform.      |

---

<a id="contents-section-23"></a>
### Summary

The glossary establishes a common normative vocabulary across compiler internals, performance tuning, SQL/KQL/streaming backends, formal OR-Tools verification, and IDE/MCP tooling so contributors, reviewers, and users share exact definitions across the specification, code, and ADRs.
