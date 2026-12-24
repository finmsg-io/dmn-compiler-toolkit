# Modules

<!-- generated-toc:start -->
## Table of contents

- [dmn-protobuf](#contents-section-1)
- [dmn-ir-protobuf](#portable-dmnir)
- [dmn-ir-codec](#portable-dmnir-codec)
- [dmn-frontend-xml](#contents-section-2)
- [dmn-frontend-dsl](#dmn-frontend-dsl)
- [dmn-feel-parser](#contents-section-3)
- [dmn-semantic-analysis](#contents-section-4)
- [dmn-runtime-ir](#contents-section-5)
- [dmn-runtime](#contents-section-6)
- [dmn-optimizer](#contents-section-7)
- [dmn-compiler](#contents-section-8)
- [dmn-generator-java](#contents-section-9)
- [dmn-generator-sparksql](#contents-section-10)
- [dmn-generator-flinksql](#dmn-generator-flinksql)
- [dmn-generator-kql](#dmn-generator-kql)
- [dmn-generator-duckdb](#dmn-generator-duckdb)
- [dmn-verifier-ortools](#dmn-verifier-ortools)
- [dmn-grpc](#contents-section-11)
- [dmn-integration-kafka-streams](#dmn-integration-kafka-streams)
- [dmn-lsp](#dmn-lsp)
- [dmn-smoke-test](#contents-section-12)
- [Opt-in: dmn-tck & dmn-tck-runner](#contents-section-13)
- [Opt-in: dmn-benchmarks](#contents-section-14)
- [Opt-in: dmn-models](#contents-section-15)
- [Standalone: dmn-generator-rust](#contents-section-16)
- [Editors & MCP App](#editors-and-mcp-app)
<!-- generated-toc:end -->


<a id="contents-section-1"></a>
## `dmn-protobuf`

Defines the canonical protobuf model in package `io.finmsg.dmn.model`.

Current schema files include:

```text
common.proto
core.proto
types.proto
feel_text.proto
feel_parsed.proto
feel.proto
decision_table.proto
drg.proto
model.proto
```

`feel.proto` defines replaceable nodes whose `oneof` representation is either textual or parsed. This includes `Feel`, `ExpressionNode`, and `BoxedExpression`. Decision-table `UnaryTest` and model `TypeConstraint` use the same text/parsed pattern.


<a id="portable-dmnir"></a>
## `dmn-ir-protobuf`

Owns the frozen portable **`DMNIR v1.0`** Protobuf schema (with retained legacy `v0` `0.0`–`0.11` read compatibility) and generated Java bindings. Its only production dependency is `protobuf-java`; it does not depend on semantic protobuf, XML, FEEL parsing, semantic analysis, or Runtime IR.

Covers full DMN 1.3/1.5/1.6 models across all 3,439 pinned official TCK cases: scalar and exact `DECIMAL128` literals, named acyclic records, boxed contexts, Gregorian dates/temporals/durations, typed decision tables, field constraints, collections, filters, built-in calls, named FEEL BKMs, inline closures, and bundled imports. See [ADR-0026](architecture/adr/adr-0026-structured-portable-dmnir.md) and [ADR-0027](architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md).

<a id="portable-dmnir-codec"></a>
## `dmn-ir-codec`

Allocation-bounded wire reader, verifier, and deterministic canonical-wire SHA-256 digester (`DmnIrCanonicalizer`) for portable `DMNIR v1.0` (plus legacy `v0` `0.0`–`0.11`) artifacts. Its production dependencies are `dmn-ir-protobuf` and `protobuf-java`; execution runtimes do not depend on it.

Performs bounded wire scanning, capability-gate validation (fail-closed on unknown capabilities or unsupported major versions), semantic graph verification, and bit-for-bit Java ↔ Rust canonical-wire SHA-256 parity. Imports are resolved only against bundled models; location hints are never fetched. See the [portable DMNIR guide](dmnir.md).

<a id="contents-section-2"></a>
## `dmn-frontend-xml`

Reads DMN XML with VTD-XML and creates a semantic `Definitions` model containing FEEL text.

Primary entry point:

```java
Definitions model = new DmnXmlReader().read(path);
```

The module also contains `DmnWriter`, `XmlEmitter`, and individual writer classes under:

```text
io.finmsg.dmn.frontend.xml.dmn.writer
```

Reader and writer coverage is symmetric for the XML-representable portion of the current protobuf model. This includes imports, item definitions and constraints, all modeled DRG elements, decision tables, invocations, boxed expressions, documentation, structured extensions, namespace/version preservation, and prefixed-DMN output.

QName `typeRef` values are resolved in element scope, stored by namespace URI, and written using an existing or collision-free declared prefix. DMNDI, artifacts, business-context metadata, and deeper arbitrary extension trees require protobuf model extensions and are not part of the current round-trip claim.


<a id="dmn-frontend-dsl"></a>
## `dmn-frontend-dsl`

ANTLR4-backed parser (`DecisionDsl.g4`), canonical formatter, and `Definitions` protobuf lowerer for concise `.decision` authoring DSL files (targeting DMN 1.6 by default). The `.g4` grammar also serves as the single source of truth for IDE plugins (IntelliJ `antlr4-intellij-adaptor` and VS Code ANTLR4 / LSP).

Primary entry point:

```java
Definitions model = new DmnDslReader().read(dslSource);
String formatted = new DmnDslReader().format(dslSource);
```

Supports models, namespaces, imports, record/collection/constrained item definitions, inputs, BKMs, literal decisions, decision tables, and inline `test` blocks with bounded parsing, comment-preserving canonical formatting (`DmnDslFormatter`), UTF-16 `SourceSpan` / `FeelSourceMap` tracking, and `.dmn`/`.dmnir` → `.decision` conversion (`DmnDslEmitter`). Because it produces the same `Definitions` protobuf as `dmn-frontend-xml`, `.decision` sources flow directly through `DmnCompiler`, `DmnFeelParser`, `DmnModelSetSemanticAnalyzer`, `DmnOptimizer`, portable `DMNIR v1.0`, Java/Rust/WebAssembly/Spark/Flink/gRPC backends, and DMN 1.3/1.5/1.6 XML export. See the [Authoring DSL guide](dsl.md).


<a id="contents-section-3"></a>
## `dmn-feel-parser`

Contains:

- ANTLR4 FEEL lexer and parser grammars
- `FeelParserFacade`
- `FeelAstBuilder`
- `DmnFeelParser`
- expression and unary-test parsing
- explicit depth-first traversal of the complete semantic model
- model-aware, multi-error syntax diagnostics
- Traffic Violation integration tests

The pass returns a copied `Definitions` message. The input semantic model remains unchanged.


<a id="contents-section-4"></a>
## `dmn-semantic-analysis`

Contains the semantic-analysis pipeline:

- global symbol collection
- requirement-aware decision scopes
- BKM parameter scopes
- sequential context-entry scopes
- FEEL name resolution
- structured item-definition property validation
- diagnostics for unknown, unavailable, duplicate, and ambiguous names
- named-type resolution and declared-type validation
- FEEL and boxed-expression type inference
- operator and built-in function validation
- decision-table, BKM, item-definition, and decision-service validation
- dependency validation, cycle detection, and deterministic compilation order
- persisted/exposed symbol and named-type bindings
- namespace-indexed cross-model imports, references, and dependency ordering

These linked semantic results now feed combined model-set Runtime IR lowering.


<a id="contents-section-5"></a>
## `dmn-runtime-ir`

Contains the immutable, protobuf-free runtime contracts and the semantic-to-runtime lowering boundary. The implemented baseline assigns deterministic integer IDs and slots across linked model namespaces, lowers structural types and every protobuf FEEL AST expression variant, and rejects unsuccessful semantic results. Decisions and functions persist lexical frames. Declared and expression-derived global references are merged into dependencies and a deterministic runtime topological order. Context types preserve stable indexed field layouts, and statically known path and descendant access carries resolved field indices. A separate optimizer produces typed constant pools and stable built-in operation bindings while preserving lossless IR.


<a id="contents-section-6"></a>
## `dmn-runtime`

Contains the process-local interpreter for executable Runtime IR. It evaluates dependency
schedules, global and lexical slots, contexts, functions and closures, core FEEL operations,
unary tests, and decision tables without depending on XML, ANTLR, or semantic protobuf models.


<a id="contents-section-7"></a>
## `dmn-optimizer`

Provides constant folding (`ConstantFoldingPass`), algebraic identity simplification (`AlgebraicSimplificationPass`), and decision table rule pruning (`DecisionTableOptimizationPass`) for Runtime IR models. Operates on `RuntimeModel` IR before process-local evaluation in `DmnRuntime` or AOT code generation in `dmn-generator-java`.


<a id="contents-section-8"></a>
## `dmn-compiler`

Owns public compiler orchestration (`DmnCompiler`), resolver-independent source-loading contracts (root-confined filesystem, classpath, and in-memory resolvers), whole-model-set semantic analysis, inline `test` execution (`DmnDslTestRunner`), Decision Scenario Synthesis (`DmnScenarioSynthesizer`), and the standalone CLI (`DmnDslCli` — packaged as `dmn-compiler-*-cli.jar` and GraalVM Native Image `dmnc` via `-Pnative-cli`).

Also provides the portable `DMNIR v1.0` compiler bridge:
- `DmnIrScalarProducer` emits verified `.dmnir` artifacts with stable identities, canonical SHA-256 digests, and bundled imports.
- `DmnIrRuntimeAdapter` adapts verified `.dmnir` artifacts directly to Runtime IR without re-parsing DMN XML or FEEL.
- `DmnIrScalarDmnExporter` synthesizes conforming DMN 1.3, 1.5, or 1.6 XML bundles solely from `.dmnir` artifacts (`10,317 / 10,317` TCK round-trip parity).

See the [DMNIR guide](dmnir.md), [User Manual](guides/user-manual.md), and [GraalVM Native Image & `dmnc` CLI Guide](guides/graalvm-native-guide.md).


<a id="contents-section-9"></a>
## `dmn-generator-java`

Provides high-performance Java source code generation directly from Runtime IR models.
`DmnJavaGenerator` generates clean, standalone, zero-reflection Java classes that evaluate decisions and expressions using direct Java control flow and indexed local variable lookup. The generated Java code requires no XML parsing, ANTLR dependency, or protobuf reflection at runtime, ensuring optimal JVM execution and low latency.

Primary entry point:

```java
DmnJavaGenerator generator = new DmnJavaGenerator();
String javaSource = generator.generate(runtimeModel);
```

Options (`DmnJavaGeneratorOptions`) allow customizing the generated package name, class name, and execution optimization strategies.


<a id="contents-section-10"></a>
## `dmn-generator-sparksql`

Provides pure native Spark / Databricks SQL query generation directly from Runtime IR models without UDF overhead. `DmnSparkSqlGenerator` lowers FEEL expressions and decision tables into standard Common Table Expression (CTE) query files (`<decision-name>.sql`) and native Spark `StructType` input schemas (`SparkSqlSchemaGenerator`), delegating query optimization and execution tuning entirely to Spark's Catalyst engine and Databricks Photon. Includes an optional zero-dependency Java runner (`DmnSparkSqlRunner`) for direct integration with `SparkSession` and `Dataset<Row>`.


<a id="dmn-generator-flinksql"></a>
## `dmn-generator-flinksql`

Provides pure-CTE Apache Flink SQL (`2.3.1`) generation directly from Runtime IR (`DmnFlinkSqlGenerator`) for bounded batch and append-only streaming message enrichment (`SchemaDdl.sql`, `AllDecisions.sql`, `EnrichmentJob.sql`), with optional lossless hybrid fallback (`FlinkSqlDecisionFunction` / `FlinkSqlModelFunction`). Verified at **`3,439 / 3,439` (`100.00%`)** pinned official OMG DMN TCK compliance (**`NATIVE 3,439 / 100.00%`** | **`FALLBACK 0 / 0.00%`**, zero UDFs, `219.9 s`).


<a id="dmn-generator-kql"></a>
## `dmn-generator-kql`

Provides pure Microsoft Kusto Query Language (KQL) code generation directly from Runtime IR (`DmnKqlGenerator`) for Azure Data Explorer (ADX), Microsoft Fabric Real-Time Intelligence, and Microsoft Sentinel with zero Azure SDK dependencies (`dmn-runtime-ir` only). Emits tabular enrichment queries (`AllDecisions.kql`) and deployable `.create-or-alter function` DDL (`CreateFunction.kql`) with exact 128-bit `decimal` literals, FEEL three-valued null logic, all decision-table hit policies, and `dmnc compile --target kql` integration via `ServiceLoader`. See [ADR-0029](architecture/adr/adr-0029-microsoft-kql-backend.md).


<a id="dmn-generator-duckdb"></a>
## `dmn-generator-duckdb`

Provides pure native **DuckDB SQL** code generation directly from Runtime IR (`DmnDuckDbGenerator`) for embedded local batch evaluation, Parquet/JSONL policy replay (`read_json_auto(...)`), and version diffs with zero UDFs and zero compile-time DuckDB dependencies (`dmn-runtime-ir` + `dmn-runtime` only; `duckdb_jdbc` is test-scoped). Emits topologically chained CTE queries (`AllDecisions.sql`) and `CREATE OR REPLACE VIEW` DDL (`DecisionsView.sql`) with `DuckDbConstantFolder`, `DuckDbNativeCodec`, balanced $O(\log N)$ `SqlRangeTreeOptimizer` binary search trees, native `IN (...)` probes, and `dmnc compile --target duckdb` integration via `ServiceLoader`. Verified at **`3,439 / 3,439` (`100.00%`)** native pure DuckDB SQL lowering (`-Ptck,tck-duckdb`) plus live embedded `jdbc:duckdb:` execution parity tests. See [DuckDB SQL Developer Guide](guides/duckdb-sql-developer-guide.md).


<a id="dmn-verifier-ortools"></a>
## `dmn-verifier-ortools`

Optional formal verification module powered by Google OR-Tools CP-SAT (`DmnOrToolsVerifier`) with zero dependency impact on `dmn-runtime` or any code generator. Uses exact coordinate-compression domain decomposition over `RuntimeDecisionTable` to mathematically prove completeness (gap freedom), disjointness (`UNIQUE` / `ANY` overlap freedom), and rule reachability (dead/shadowed rule detection), returning concrete counterexample witnesses verifiable against `DmnRuntime`. See [ADR-0030](architecture/adr/adr-0030-ortools-cpsat-formal-verifier.md).


<a id="contents-section-11"></a>
## `dmn-grpc`

Provides transport-neutral gRPC service contract definitions (`evaluation.proto`), Java gRPC service adapter generators (`DmnGrpcGenerator`), strongly-typed protobuf schema generators (`TypedProtoSchemaGenerator`), bidirectional Proto-to-Java value converters (`DmnGrpcValueConverter`), and a standalone/GraalVM Native Image gRPC sidecar (`dmn-grpc-*-sidecar.jar` / `dmn-grpc-native`) backed by compiled Java decision engines (`dmn-generator-java`). Built using pure `grpc-java` without framework overhead; verified at `3,439 / 3,439` TCK on both generic and typed gRPC.


<a id="dmn-integration-kafka-streams"></a>
## `dmn-integration-kafka-streams`

Provides deterministic, in-process **Apache Kafka Streams `4.x`** integration (`DmnKafkaStreamsEvaluator`, `DmnFixedKeyProcessorSupplier`, `DmnLosslessJsonSerde`, `DmnRecordCodec`, `DmnOutcomeEnvelope`, `DmnOutcomeHeaders`, and `DmnTombstonePolicy`) without pulling Kafka dependencies into `dmn-runtime` or compiler modules into streaming runtimes. Preserves exact `BigDecimal` precision and `$dmnType` temporals, honors Kafka tombstone policies (`PASS_THROUGH_TOMBSTONE` by default), distinguishes FEEL `null` results from tombstones, and routes malformed payloads or domain errors into typed `dmn.outcome/1` envelopes with Kafka headers for zero-deserialization DLQ routing. See [ADR-0022](architecture/adr/adr-0022-kafka-streams-integration-and-outcome-contract.md).


<a id="dmn-lsp"></a>
## `dmn-lsp`

Provides a pure-Java Language Server Protocol (LSP 3.17) server and bounded workspace-sandboxed MCP server (`DmnLspServerMain`, packaged as `dmn-lsp-*-server.jar` and GraalVM Native Image `dmn-lsp`) backed directly by `dmn-compiler`, `dmn-frontend-dsl`, `DmnDslFormatter`, `DmnDslTestRunner`, and `DmnScenarioSynthesizer`.

- **LSP mode (default):** Unsaved in-memory overlays, versioned cancellation, live diagnostics with UTF-16 `SourceSpan` ranges, hover, cross-file go-to-definition, document symbols, code lenses, comment-preserving formatting, completions, DRG graph preview (`dmn/drgGraph`), `.dmn`/`.dmnir` → `.decision` conversion, and inline test execution (`dmn.runTests`).
- **MCP mode (`--mcp --workspace <dir> [--allow-write]`):** Exposes **17** bounded tools (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_evaluate`, `dmn_diff_policy`, `dmn_drg_graph`, `dmn_compile_dmnir`, `dmn_export_dmn_xml`, `dmn_synthesize_scenarios`, `dmn_convert_to_decision`, `dmn_list_models`, `dmn_prove_table_health`, `dmn_calibrate_thresholds`, `dmn_preview_target`, `dmn_counterfactual`, `dmn_import_kql`, `dmn_workbench`), pruned resources, authoring prompts, and the embedded single-file DMN Workbench MCP App (`ui://dmn/workbench.html`). See the [LSP & VS Code Guide](guides/lsp-and-vscode-guide.md) and [MCP Server Tutorial](guides/mcp-server-tutorial.md).


<a id="contents-section-12"></a>
## `dmn-smoke-test`

Provides downstream consumer integration smoke tests validating packaged artifacts, clean runtime dependency isolation, and public API stability. Tests compile external DMN models via `DmnCompiler` and evaluate via `DmnRuntime` and dynamically compiled Java bytecode (`dmn-generator-java`) with zero repository test harness leakage.


<a id="contents-section-13"></a>
## Opt-in: `dmn-tck` & `dmn-tck-runner`

- **`dmn-tck`**: Pre-compiled `DMNIR v1.0` archive (`172` deduplicated `.dmnir` artifacts) backing portable DMNIR Java and standalone Rust TCK verification.
- **`dmn-tck-runner`**: Conformance runner for OMG DMN Technology Compatibility Kit (TCK) test cases. Embeds the official vendor-neutral [OMG DMN TCK repository](https://dmn-tck.github.io/tck/) as a submodule (`83608b156ec261462f55d9826ea11bc44f3d9c7d`, **3,439 CL2/CL3 cases**) and verifies all **11 execution backends** (`37,829 / 37,829` passing outcomes) plus DMNIR → DMN 1.3/1.5/1.6 XML round-trip (`10,317 / 10,317`). Authoritative figures and reproduction commands live in the [TCK conformance record](tck-conformance.md).


<a id="contents-section-14"></a>
## Opt-in: `dmn-benchmarks`

Provides JMH 1.37 microbenchmarks, DataFaker reference model workloads, and cross-provider benchmark harnesses (`benchmarks/cross-provider/`) comparing Toolkit backends (Interpreter, Generated Java, Standalone Rust / Arrow FFI, Spark SQL, Flink SQL) against external DMN engines. See the [Performance & Benchmarks Guide](guides/performance-and-benchmarks.md) for current measured results, host configuration, and methodology boundaries.


<a id="contents-section-15"></a>
## Opt-in: `dmn-models`

Provides structured multi-file DMN model directory suites (`loan-approval`, `order-fulfillment`, `discount-calculation`) and an in-memory Java streaming ingestion/resolution API (`DmnStreamBundle`, `DmnStreamResolver`) for streaming multi-file DMN models from ZIP archives, directory trees, classpath resources, and input stream maps without disk unpacking.


<a id="contents-section-16"></a>
## Standalone: `dmn-generator-rust`

Standalone Rust 2024 crate consuming portable `.dmnir` Protobuf artifacts (`v1.0` + legacy `v0`) with zero JVM runtime dependency and zero external crates in generated code:

- **Native Rust (`evaluate(&BTreeMap)`):** Verified at **3,439 / 3,439 (100.00%)** pinned official TCK cases with bit-for-bit Java ↔ Rust canonical-wire SHA-256 parity and offline tarball packaging (`tools/package_rust_generator.py`).
- **Typed & Arrow FFI (`pub mod typed`, `pub mod arrow_ffi`):** Stack-inline `DECIMAL128`, `evaluate_batch`, and zero-copy Apache Arrow C Data Interface FFI.
- **WebAssembly (`--target wasm` / `wasm32-unknown-unknown`):** Standalone zero-dependency `.wasm` binaries (`pub mod wasm_abi`), `dmn_schema.json`, and `dmn_wasm_host.mjs` powering the [Live WASM Playground](playground.md).

See the [Standalone Rust Generator Guide](guides/rust-generator-guide.md) and [WebAssembly Usage Guide](guides/webassembly-guide.md).


<a id="editors-and-mcp-app"></a>
## Editors & MCP App

- **`editors/vscode`:** Self-contained VS Code extension (`.vsix`) providing TextMate syntax highlighting for `.decision` / FEEL, stdio LSP client, Test Explorer integration, DRG Webview preview, `.dmn`/`.dmnir` → `.decision` conversion, and compile/export commands.
- **`editors/mcp-app`:** Single-file **DMN Workbench** MCP App (`ui://dmn/workbench.html`, `@modelcontextprotocol/ext-apps`) bundled into `dmn-lsp` for interactive DRG visualization, live evaluation, diagnostics/tests, and DSL conversion inside MCP-capable hosts.
