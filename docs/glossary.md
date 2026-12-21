# Glossary [NORMATIVE]

<!-- generated-toc:start -->
## Table of contents

- [Terms and definitions](#contents-section-1)
<!-- generated-toc:end -->

Accepted design decisions are indexed in the
[ADR guide](architecture/adr/generall-adr.md); they are not duplicated here. Module dependency
rules are defined by [Chapter 7](architecture/chapters/07-Maven%20Modules.md) and contributor
conventions by the [style guide](dev/style.md).

<a id="contents-section-1"></a>
## Terms and definitions

<a id="contents-section-2"></a>
### Purpose

This glossary defines the terminology used throughout the DMN Compiler Toolkit.

The definitions are normative for this project and may differ from informal usage in compiler literature.

---

<a id="contents-section-3"></a>
### A

#### Abstract Syntax Tree (AST)

A tree representation of a parsed FEEL expression.

The AST represents the syntactic structure of an expression while removing the concrete grammar syntax.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Plus["Binary(+)"] --> A["Variable(a)"]
    Plus --> Mult["Binary(*)"]
    Mult --> B["Variable(b)"]
    Mult --> C["Variable(c)"]
```

---

<a id="contents-section-4"></a>
### B

#### Backend

A component that transforms the Runtime IR or Portable DMNIR `v1.0` into an executable target.

Supported backends (10 TCK-verified targets + WebAssembly):

* Java (`dmn-runtime` interpreter, `dmn-generator-java`, DMNIR → Java)
* Standalone Rust (`dmn-generator-rust`, zero external crates, Arrow FFI, Panama FFM `cdylib`)
* WebAssembly (`wasm32-unknown-unknown`, frozen `wasm_abi` v1)
* Apache Spark SQL (`dmn-generator-sparksql`, pure CTE)
* Apache Flink SQL (`dmn-generator-flinksql`, pure CTE & streaming enrichment)
* Microsoft KQL (`dmn-generator-kql`, ADX / Fabric Eventhouse / Sentinel)
* Apache Kafka Streams `4.x` (`dmn-integration-kafka-streams`, pluggable runtimes)
* gRPC (`dmn-grpc`, generic & typed Netty HTTP/2 + GraalVM native sidecar)

---

#### BKM (Business Knowledge Model)

A reusable decision logic component defined by the DMN specification.

A BKM behaves similarly to a function.

---

<a id="contents-section-5"></a>
### C

#### Canonical Representation

The authoritative internal representation used by the compiler.

For this project:

```text
Semantic Model
```

is the canonical representation of a DMN model.

---

#### Code Generation

The compiler stage that converts Runtime IR into executable artifacts.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    ir["Runtime IR"] --> java["Java Source"]
```

---

#### Compilation

The complete transformation from DMN XML into executable output.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    xml["DMN XML"] --> pipeline["Compiler Pipeline"]
    pipeline --> ir["Runtime IR"]
    ir --> java["Generated Java"]
```

---

#### Compiler Facade

The public one-call compiler orchestration API (`DmnCompiler`) that loads model source graphs, drives parsing, semantic analysis, and lowers models into executable Runtime IR (`DmnCompiledModel`).

---

#### Compiler Pass

An isolated transformation or analysis step within the compiler.

Each pass has exactly one responsibility.

Examples:

* Type Resolution
* Constant Folding
* Runtime IR Generation

---

#### Compiler Pipeline

The ordered sequence of compiler passes executed during compilation.

---

#### Constant Folding

An optimization that evaluates constant expressions during compilation.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    expression["10 + 20"] --> result["30"]
```

---

<a id="contents-section-6"></a>
### D

#### Decision

A unit of executable business logic defined by DMN.

---

#### Decision Graph

The directed dependency graph connecting decisions, input data, and BKMs.

Also known as the Decision Requirements Graph (DRG).

---

#### Decision Table

A tabular representation of business rules consisting of:

* inputs
* outputs
* rules
* hit policy

---

#### Diagnostic

A structured message produced during compilation.

Categories include:

* Error
* Warning
* Information
* Hint

---

#### DRG (Decision Requirements Graph)

The dependency graph defined by the DMN specification.

---

<a id="contents-section-7"></a>
### E

#### Execution Graph

The optimized runtime dependency graph stored inside Runtime IR.

Unlike the DRG, it contains only executable runtime information.

---

#### Extension Point

A stable interface intended for future compiler extensions.

Examples:

* Compiler passes
* Code generators
* Custom functions

---

<a id="contents-section-8"></a>
### F

#### FEEL

Friendly Enough Expression Language.

The expression language defined by the OMG DMN specification.

---

#### FEEL AST

The Abstract Syntax Tree produced from FEEL expressions.

All compiler analysis operates on the AST rather than source text.

---

#### Frontend

The compiler component responsible for reading DMN XML.

Responsibilities include:

* XML parsing
* namespace handling
* diagnostics

---

<a id="contents-section-9"></a>
### I

#### Immutable

An object whose state cannot change after creation.

The Semantic Model, FEEL AST, and Runtime IR are immutable.

---

#### Intermediate Representation (IR)

A representation used internally by the compiler between stages.

Examples:

* Semantic Model
* Runtime IR

---

#### ISV (Independent Software Vendor)

An organization or third-party company that develops and sells software applications (e.g., Core Banking, payment orchestration, TMS, or AML platforms) that can embed or integrate the DMN engine and compiler toolkit.

---

<a id="contents-section-10"></a>
### J

#### Java Generator

The backend that produces Java source code from Runtime IR.

---

<a id="contents-section-11"></a>
### L

#### Lowering

The process of transforming a high-level representation into a lower-level representation suitable for execution.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    semantic["Semantic Model"] --> ir["Runtime IR"]
```

---

<a id="contents-section-12"></a>
### M

#### Model Validator

A compiler component responsible for structural validation.

It performs checks before semantic analysis.

---

<a id="contents-section-13"></a>
### O

#### Optimization

A compiler transformation that improves performance without changing observable behavior.

Examples:

* Constant Folding
* Inlining
* Dead Decision Elimination

---

<a id="contents-section-14"></a>
### P

#### Pass

See **Compiler Pass**.

---

#### Pass Manager

The compiler component responsible for scheduling and executing compiler passes.

---

#### Pipeline

The ordered sequence of compiler stages.

---

#### Protobuf

Protocol Buffers.

The schema language used for the Semantic Model.

---

<a id="contents-section-15"></a>
### R

#### Reference Resolution

The compiler process that connects symbolic references with their targets.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    decision["Decision A"] --> input["InputData X"]
```

---

#### Runtime

The execution engine responsible for evaluating compiled decisions.

The runtime performs:

* no XML parsing
* no FEEL parsing
* no semantic analysis

---

#### Runtime IR

The Runtime Intermediate Representation.

A compact execution-oriented representation consumed by code generators and interpreters.

Characteristics:

* immutable
* optimized
* XML independent
* FEEL independent

---

<a id="contents-section-16"></a>
### S

#### Semantic Analysis

Compiler phase that verifies semantic correctness.

Examples:

* type checking
* reference resolution
* dependency analysis

---

#### Semantic Model

The compiler's canonical representation of a DMN model.

It contains business semantics but no XML-specific information.

---

#### Source Location

The position of an element within the original DMN source document.

Typically:

* file
* line
* column

Used for diagnostics.

---

#### SSI (Standard Settlement Instructions)

Pre-established agreements specifying the counterparty account and routing details (e.g., BIC, depository accounts, clearing channels) used to settle financial transactions automatically and evaluate decision tables or payment routing policies.

---

<a id="contents-section-17"></a>
### T

#### TCK (Technology Compatibility Kit) Runner

The conformance test execution harness (`dmn-tck-runner`) that verifies DMN specification compliance against standard OMG DMN TCK test cases.

---

#### TCO (Total Cost of Ownership)

The comprehensive financial metric capturing all direct and indirect expenses associated with acquiring, deploying, operating, licensing, and maintaining a software platform and compute infrastructure over its entire operational lifecycle.

---

#### Type Inference

Automatic determination of FEEL expression types.

---

#### Type Resolution

The compiler process of resolving named types into internal representations.

---

<a id="contents-section-18"></a>
### V

#### Validation

The process of checking whether a model satisfies structural and semantic constraints.

Validation occurs in multiple compiler stages.

---

<a id="contents-section-19"></a>
### X

#### XML Frontend

The compiler component responsible for reading and writing DMN XML.

The XML Frontend is not part of the runtime.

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
| FEEL     | Friendly Enough Expression Language                                |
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

The following terms describe the progression of a DMN model through the compiler.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    XML["DMN XML"] --> Front["XML Frontend"]
    Front --> Sem["Semantic Model"]
    Sem --> AST["FEEL AST"]
    AST --> Ana["Semantic Analysis"]
    Ana --> Opt["Optimization"]
    Opt --> IR["Runtime IR"]
    IR --> Gen["Code Generator"]
    Gen --> Exec["Executable Artifact"]
```

Each stage has a clearly defined input and output, ensuring that responsibilities remain separated and transformations are deterministic.

---

<a id="contents-section-22"></a>
### Naming conventions

Throughout this specification, the following naming conventions are used consistently:

| Term          | Meaning                                                                                       |
| ------------- | --------------------------------------------------------------------------------------------- |
| **Model**     | A high-level representation of DMN semantics (e.g., Semantic Model, Runtime Model).           |
| **IR**        | An intermediate representation optimized for compiler processing or execution.                |
| **Pass**      | A single compiler transformation or analysis step.                                            |
| **Phase**     | A group of related compiler passes (e.g., Semantic Analysis, Optimization).                   |
| **Frontend**  | Components that ingest and parse source artifacts.                                            |
| **Backend**   | Components that generate executable artifacts from the Runtime IR.                            |
| **Runtime**   | Components responsible only for executing compiled models.                                    |
| **Generator** | A backend that emits code or executable artifacts for a specific target language or platform. |

---

<a id="contents-section-22b"></a>
### Java & Rust Performance Tuning Terms

| Term | Normative Definition |
| --- | --- |
| **Boxed-to-Primitive Specialization (`JAVA-OPT-01/02`)** | Code-generation optimizations in `dmn-generator-java` that eliminate `BigDecimal` / `Object` allocations on hot paths, hoist immutable rule tables/constants to `static final` fields, and avoid reflection ([ADR-0013](architecture/adr/adr-0013-no-reflection-in-generated-code.md)), reaching `13.70M ops/s` (Small) / `3.44M ops/s` (Medium) / `209.5k ops/s` (Big) in JMH. |
| **Zero-Crate `Decimal128` (`Coeff` / `dmn-generator-rust`)** | Exact 34-digit IEEE-754 decimal arithmetic emitted directly into standalone Rust crates with zero external Cargo dependencies, sustaining `68.99M–263.2M ops/s` in native Rust benchmarks. |
| **Typed Rust API (`pub mod typed`)** | Zero-allocation, strongly typed Rust struct inputs and outputs emitted alongside dynamic `evaluate(&BTreeMap)` to eliminate `BTreeMap` lookups and string hashing on latency-critical paths. |
| **Apache Arrow C Data Interface FFI (`pub mod arrow_ffi`)** | Zero-dependency columnar ABI emitted by `dmn-generator-rust` (`ArrowSchema`, `ArrowArray`) enabling zero-copy batch evaluation from Python (PyArrow/Polars), DuckDB, Spark, and Java Panama FFM. |
| **Panama FFM `cdylib` (`dmn-generator-rust --target cdylib`)** | Native Linux/macOS/Windows shared library exporting 64-bit pointer-safe C-ABI functions (`dmn_ffm_alloc`, `dmn_ffm_dealloc`, `dmn_ffm_eval_json`) invoked directly from JDK 25 Foreign Function & Memory API without JNI boilerplate ([ADR-0023](architecture/adr/adr-0023-kafka-streams-pluggable-execution-runtimes.md)). |
| **Frozen `wasm_abi` v1 (`--target wasm`)** | Stable linear-memory C-ABI contract (`dmn_abi_version() == 1`, `dmn_alloc`, `dmn_dealloc`, `dmn_schema_json`, `dmn_eval_json`) + zero-dependency `dmn_wasm_host.mjs` for browser, Node.js, Cloudflare Workers, and polyglot Wasm hosts. |
| **JMH Tiered Benchmarks (Small / Medium / Big)** | Reproducible microbenchmark tiers (`small-traffic-violation`, `medium-abigone`, `big-ch11-loan-origination`) tracked against `docs/assets/jmh-baseline-1.3.json`; see [Performance & Benchmarks](guides/performance-and-benchmarks.md). |

---

<a id="contents-section-22c"></a>
### Data, Streaming & Analytics Backends (Spark SQL, Flink SQL, KQL, Kafka Streams)

| Term | Normative Definition |
| --- | --- |
| **Apache Spark SQL Pure-CTE Backend (`dmn-generator-sparksql`)** | Lowers Runtime IR into topologically ordered `WITH cte_N AS (...)` SQL queries with zero UDFs required (`3,439 / 3,439` native OMG TCK passes on Spark `4.2.0`), wired via `SparkSqlTargetArtifactProvider` SPI. |
| **Apache Flink SQL Pure-CTE & Streaming Backend (`dmn-generator-flinksql`)** | Lowers Runtime IR into stateless pure-CTE Flink SQL and append-only streaming enrichment jobs (`INSERT INTO ... SELECT ...`) with `3,439 / 3,439` native TCK passes, schema DDL generation, and `FlinkSqlTargetArtifactProvider` SPI. |
| **`SqlCteOptimizer` (CSE & Janino Stage Splitting)** | Shared `dmn-runtime-ir` optimizer (`SQL-OPT-01`) that extracts common subexpressions and partitions large CTE expressions into ~12 KB stages to stay well under Spark/Flink Janino 64 KB bytecode limits. |
| **`SqlRangeTreeOptimizer` (Balanced Range-Tree Lowering)** | Shared `dmn-runtime-ir` optimizer (`SQL-OPT-02`) that transforms `>= 16`-rule monotonic numeric decision tables into $O(\log N)$ balanced binary `CASE`/`iff` trees across Spark SQL, Flink SQL, and Microsoft KQL. |
| **`SqlNumericNarrowing` (`DECIMAL(18, s)` Compact Mode)** | Static range/scale inference (`SQL-OPT-02`) that safely narrows `DECIMAL(38, 10)` to 64-bit unboxed `DECIMAL(18, s)` in Flink SQL (`autoCompactDecimal`), eliminating heap `BigDecimal` allocation for up to `2.05×` throughput gain. |
| **Microsoft KQL Backend (`dmn-generator-kql`)** | Zero-Azure-SDK pure KQL generator ([ADR-0029](architecture/adr/adr-0029-microsoft-kql-backend.md)) targeting Azure Data Explorer (ADX), Microsoft Fabric Eventhouse, and Microsoft Sentinel (`3,439 / 3,439` native TCK passes, exact 128-bit `decimal(...)`, vectorized `in (...)` hash-sets, tabular & `.create-or-alter function` modes, live Docker Kustainer parity, and `KqlTargetArtifactProvider` SPI). |
| **Apache Kafka Streams `4.x` Integration (`dmn-integration-kafka-streams`)** | In-process `FixedKeyProcessorSupplier` (`DmnKafkaStreamsTopology`, [ADR-0022](architecture/adr/adr-0022-kafka-streams-integration-and-outcome-contract.md)) supporting pluggable runtimes (Generated Java, atomic hot-reload `DmnRuntime`, Chicory WASM, Panama FFM Rust `cdylib`), lossless JSON/Protobuf/Avro serde, `dmn.outcome/1` headers, and tombstone/DLQ policies (`3,439 / 3,439` TCK). |

---

<a id="contents-section-22d"></a>
### Formal Verification & Optimization (Google OR-Tools CP-SAT)

| Term | Normative Definition |
| --- | --- |
| **OR-Tools CP-SAT Formal Verifier (`dmn-verifier-ortools`)** | Optional 20th Maven module ([ADR-0030](architecture/adr/adr-0030-ortools-cpsat-formal-verifier.md)) using Google OR-Tools CP-SAT (`ortools-java:9.14.6206`) with zero compile dependency on `dmn-runtime` or `dmn-compiler`; integrates via `ServiceLoader` SPIs. |
| **Coordinate Compression (`ColumnDomainEncoder`)** | Exact partition of infinite numeric/string/boolean FEEL domains into finite elementary cells (`(-∞, b₁)`, `b₁`, `(b₁, b₂)`, …) so CP-SAT proofs over `BigDecimal` ranges are mathematically sound and complete. |
| **Table Health Proof (`DmnTableHealthProof`)** | Formal CP-SAT proof of decision-table **completeness** (gap freedom), **overlap freedom** (`UNIQUE` / `ANY` conflict detection), and **dead/shadowed rules**, returning concrete counterexample witnesses and runnable `.decision` `test` blocks. |
| **L0+L1 Optimal Counterfactual (`DmnOrToolsCounterfactualSolver`)** | Multi-decision DRG counterfactual search (`dmnc counterfactual --solver cp-sat`) that finds the mathematically minimal input change (fewest changed fields, then closest boundary) while locking `--immutable` fields and self-verifying against `DmnRuntime`. |
| **DRG Witness Synthesis (`DmnOrToolsDrgWitnessSynthesizer`)** | Multi-decision CP-SAT witness generator that computes root inputs achieving `100%` live-rule coverage across chained DRG decision tables. |
| **Fraud Threshold Calibration (`DmnFraudThresholdOptimizer`)** | Applied CP-SAT optimizer (`dmn_calibrate_thresholds` MCP tool) that calibrates numeric DMN thresholds against labeled transactions to minimize false positives under a hard regulatory recall constraint, emitting a `DmnRuntime`-verified `.decision` model. |

---

<a id="contents-section-22e"></a>
### Authoring, LSP Server, MCP Server & Plugins

| Term | Normative Definition |
| --- | --- |
| **`.decision` Authoring DSL** | Concise, Git-friendly textual DMN syntax (`dmn-frontend-dsl`, ANTLR4 `DecisionDsl.g4`) that lowers into the exact same DMN 1.6 `Definitions` protobuf model as `dmn-frontend-xml` and supports inline `test "..."` blocks. |
| **DMNIR (`v1.0`)** | Authoritative portable structured Protobuf intermediate representation (`dmn-ir-protobuf`, `dmn-ir-codec`, [ADR-0026](architecture/adr/adr-0026-structured-portable-dmnir.md), [ADR-0027](architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)) with canonical-wire SHA-256 digests shared across Java, Rust, WebAssembly, and DMN XML export. |
| **`dmnc` (GraalVM Native CLI)** | Ahead-of-time zero-JDK executable built via GraalVM `native-image` (`-Pnative-cli`), verified across 11 subcommands (`check`, `format`, `test`, `compile`, `export`, `synthesize`, `init --target ...`, `lint`, `diff`, `counterfactual`, exit codes) on Linux, macOS, and Windows. |
| **LSP Server (`dmn-lsp`)** | Pure-Java Language Server Protocol `3.17` stdio server (`dmn-lsp-*-server.jar`) backed by `OverlayDmnModelResolver` (live unsaved buffers & cross-file imports), UTF-16 `SourceLineIndex`, `$/cancelRequest`, DRG preview (`dmn/drgGraph`), live KQL/Spark/Flink preview (`dmn/previewTarget`), and CP-SAT proofs (`dmn/proveTableHealth`). |
| **MCP Server (`dmn-lsp --mcp`)** | Bounded, workspace-sandboxed Model Context Protocol stdio server exposing **15 golden-contract-locked tools** (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_evaluate`, `dmn_diff_policy`, `dmn_drg_graph`, `dmn_compile_dmnir`, `dmn_export_dmn_xml`, `dmn_synthesize_scenarios`, `dmn_convert_to_decision`, `dmn_list_models`, `dmn_prove_table_health`, `dmn_calibrate_thresholds`, `dmn_preview_target`, `dmn_workbench`) with read-only default and `SANDBOX_VIOLATION` path protection. |
| **DMN Workbench MCP App (`ui://dmn/workbench.html`)** | Embedded, CSP-safe interactive webview UI (`editors/mcp-app`, verified via Playwright Chromium E2E) providing an interactive DRG viewer, live evaluator + rule trace, diagnostics/tests, policy replay diff, `.dmn`/`.dmnir` converter, and live **KQL / SQL Preview** tab inside Antigravity and MCP-App hosts. |
| **VS Code Extension (`dmn-decision-dsl` `.vsix`)** | Thin TypeScript LSP client (`editors/vscode`) providing `.decision` TextMate highlighting, live diagnostics, formatting, hover, cross-file go-to-definition, Test Explorer, `✓ Prove Table Health` CodeLens with 1-click witness insertion, and side-by-side KQL / Spark SQL / Flink SQL live preview (`dmn.previewTargetCode`). |
| **Antigravity Plugin (`editors/mcp-app/plugin-template/`)** | Ready-to-install Antigravity plugin manifest (`plugin.json` + `mcp_config.json`) wiring `dmn-lsp --mcp` and `ui://dmn/workbench.html` into Antigravity's chat, side pane, and full-page sidebar. |
| **Decision Scenario Synthesizer (`DmnScenarioSynthesizer`)** | Compiler analysis tool (`dmnc synthesize` and `dmn_synthesize_scenarios`) that derives minimal concrete input witnesses covering decision-table rules and emits runnable `.decision` `test "..."` blocks. |

---

<a id="contents-section-23"></a>
### Summary

The glossary establishes a common vocabulary for contributors, reviewers, and users of the DMN Compiler Toolkit. By using these definitions consistently across the architecture specification, source code, API documentation, and ADRs, the project minimizes ambiguity and makes collaboration easier as the codebase and community grow.
