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
- [dmn-grpc](#contents-section-11)
- [dmn-lsp](#dmn-lsp)
- [dmn-smoke-test](#contents-section-12)
- [Opt-in: dmn-tck-runner](#contents-section-13)
- [Opt-in: dmn-benchmarks](#contents-section-14)
- [Opt-in: dmn-models](#contents-section-15)
- [Planned modules](#contents-section-16)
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

Owns the experimental portable DMNIR schema `dmnir/v0/dmnir.proto` and generated Java bindings
in `io.finmsg.dmn.dmnir.proto.v0`. Its only production dependency is `protobuf-java`; it does
not depend on semantic protobuf, XML, FEEL parsing, semantic analysis or Runtime IR.

The first slice represents scalar models, declarations and variables, bundled import aliases,
namespace-qualified references, evaluation order, exact decimals and explicit null/boolean/string
literals. Binary round-trip tests cover identity preservation, decimals beyond binary64 precision,
signed scale, default-valued literal presence and version/capability metadata.
Schema 0.1 adds typed unary/binary/conditional trees with explicit operator numbers and an exact
version/capability profile; schema 0.0 remains supported.
Schema 0.2 adds named acyclic records and resolved field access while preserving source type
identity, optional field IDs and declaration order. Runtime field indexes remain derived locally.

Schema 0.3 adds ordered boxed contexts and decision-local binding identities, with runtime slots
derived by consumers. Schema 0.4 adds Gregorian dates, 0.5 adds typed decision tables, 0.6 adds scalar field constraints, 0.7 adds named scalar collections, 0.8 adds boolean filters, 0.9 adds built-in calls, 0.10 adds named FEEL BKMs, and 0.11 adds inline FEEL closures and temporal/collection/boxed-expression coverage across all 3,407 pinned official TCK cases.
The separate codec validates profiles 0.0 through 0.11, and the compiler layer adapts verified artifacts to Runtime IR (`dmnir -> java`), feeds standalone Rust generation (`dmn-generator-rust`), and synthesizes conforming DMN 1.3/1.5/1.6 XML (`DmnIrScalarDmnExporter`, default DMN 1.6). The `v0` namespace remains pre-`v1` and does not yet establish stable `v1` wire compatibility or canonical content hashing.
See [ADR-0026](architecture/adr/adr-0026-structured-portable-dmnir.md) for the accepted architecture.

<a id="portable-dmnir-codec"></a>
## `dmn-ir-codec`

Bounded reader and verifier for portable DMNIR schemas 0.0 through 0.11. Its production dependencies
are `dmn-ir-protobuf` and `protobuf-java`; existing execution modules do not depend on it.
The reader performs an allocation-bounded wire scan, generated decoding and semantic graph
checks before returning an immutable verified-artifact wrapper. Imports are resolved only
against bundled models; location hints are never fetched.

See the [portable DMNIR guide](dmnir.md) for the public API, exact default budgets,
strict compatibility policy, typing rules, diagnostics and limitations.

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

Supports models, namespaces, imports, record/collection/constrained item definitions, inputs, BKMs, literal decisions, decision tables, and inline `test` blocks with bounded parsing and source-positioned diagnostics. Because it produces the same `Definitions` protobuf as `dmn-frontend-xml`, `.decision` sources flow directly through `DmnCompiler`, `DmnFeelParser`, `DmnModelSetSemanticAnalyzer`, `DmnOptimizer`, portable DMNIR, Java/Rust/Spark/gRPC backends, and DMN 1.3/1.5/1.6 XML export. See the [Authoring DSL guide](dsl.md) for syntax, inline tests, and the runnable CLI (`dmn-compiler-*-cli.jar`).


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

The experimental `DmnIrRuntimeAdapter` also accepts verified scalar portable DMNIR, derives local
Runtime IR and preserves namespace-qualified identity bindings. Its evaluation entry point uses
the existing runtime and returns decisions by stable element ID. This path does not parse DMN or
FEEL. The compiler depends on the dedicated codec and wire schema; the execution runtime does not.
`DmnIrScalarProducer` uses the source compiler pipeline to emit verified scalar artifacts with
stable identities and bundled imports. Unsupported features are rejected explicitly.
`DmnIrScalarDmnExporter` synthesizes an immutable DMN 1.6 XML bundle from an admitted scalar
artifact subset without original sources or external writes.
Profile 0.2 additionally retains named record identity before structural lowering, derives verified
field layouts and exports named record declarations with namespace-correct type references.
See the [DMNIR guide](dmnir.md) for producer and adapter scope and API.

Owns public compiler orchestration and resolver-independent source-loading contracts.
The current source layer defines stable source identities, immutable source bytes, import
requests, deterministic resolution results, and root-confined filesystem, classpath, and
in-memory resolvers. Its bounded transitive loader parses each stable source identity once
and returns an immutable, deterministically ordered set of loaded models, import edges, and
import-structure diagnostics. Missing, ambiguous, duplicate, and cyclic imports invalidate the
result without discarding the safely loaded partial graph. The shared compiler diagnostic contract
adds type-safe severity and phase, stable string codes, source and optional model identity, import
context, related sources, and canonical cycle paths. Only `ERROR` diagnostics invalidate results.
The whole-model-set semantic analyzer applies explicit load and FEEL phase gates, analyzes every
valid parsed model against the complete repository, and returns source-addressable semantic models
with per-model compilation order and bindings. FEEL and semantic failures are adapted to the shared
compiler diagnostic contract.
`DmnCompiler` is the supported one-call facade. Immutable options carry graph limits; the
compilation result retains loaded and semantic stage evidence, authoritative diagnostics, and an
optional optimized linked Runtime IR model. Error diagnostics gate later phases, and expected
lowering failures are normalized at the compiler boundary.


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

Provides pure-CTE Apache Flink SQL (`2.3.1`) generation directly from Runtime IR (`DmnFlinkSqlGenerator`) for bounded batch and append-only streaming message enrichment (`SchemaDdl.sql`, `AllDecisions.sql`, `EnrichmentJob.sql`), with optional lossless hybrid fallback (`FlinkSqlDecisionFunction` / `FlinkSqlModelFunction`). Verified at **`3,437 / 3,437` (`100.00%`)** pinned official OMG DMN TCK compliance (**`NATIVE 3,437 / 100.00%`** | **`FALLBACK 0 / 0.00%`**, zero UDFs, `219.9 s`).


<a id="contents-section-11"></a>
## `dmn-grpc`

Provides transport-neutral gRPC service contract definitions (`evaluation.proto`), Java gRPC service adapter generators (`DmnGrpcGenerator`), strongly-typed protobuf schema generators (`TypedProtoSchemaGenerator`), and bidirectional Proto-to-Java value converters (`DmnGrpcValueConverter`) backed by compiled Java decision engines (`dmn-generator-java`). Built using pure `grpc-java` without framework overhead.


<a id="dmn-lsp"></a>
## `dmn-lsp`

Provides a pure-Java Language Server Protocol (LSP 3.17) server over stdio JSON-RPC 2.0 (`DmnLspServerMain`, packaged as `dmn-lsp-*-server.jar`) backed directly by `dmn-compiler`, `dmn-frontend-dsl`, `DmnDslFormatter`, and `DmnDslTestRunner`. Supports unsaved in-memory document overlays, versioned stale-result cancellation/discard, live compiler and DSL diagnostics with UTF-16 `SourceSpan` ranges, comment-preserving canonical formatting, bounded deterministic symbol/field/built-in completions, and inline `test` execution (`dmn.runTests`) powering the bounded VS Code extension in `editors/vscode`.


<a id="contents-section-12"></a>
## `dmn-smoke-test`

Provides downstream consumer integration smoke tests validating packaged artifacts, clean runtime dependency isolation, and public API stability. Tests compile external DMN models via `DmnCompiler` and evaluate via `DmnRuntime` and dynamically compiled Java bytecode (`dmn-generator-java`) with zero repository test harness leakage.


<a id="contents-section-13"></a>
## Opt-in: `dmn-tck-runner`

Provides a conformance runner for OMG DMN Technology Compatibility Kit (TCK) test cases.
`DmnToolkitTckEngine` decodes TCK test case definitions (`TckTestCaseReader`), feeds input values into `DmnCompiler` and `DmnRuntime` / `DmnJavaGenerator`, and asserts spec conformance across decision tables, expressions, and model relationships.

Embeds the official vendor-neutral [OMG DMN TCK repository](https://dmn-tck.github.io/tck/) (`https://github.com/dmn-tck/tck.git`) as a submodule:
- **Current executed set**: 3,437 cases across 172 deduplicated `.dmnir` `v1.0` / XML test models (revision `ce9dbb4fd378cd5e07f38282dd32ad253b22d940`), evaluated across all 7 backends (24,059 passing backend outcomes) plus DMNIR → DMN 1.3/1.5/1.6 XML round-trip (10,311 additional passing executions).
- **Accounting**: every terminal outcome is retained in the machine-readable report; only
  `PASSED` counts toward conformance. The authoritative revision and detailed evidence are
  maintained in the [TCK conformance record](tck-conformance.md).


<a id="contents-section-14"></a>
## Opt-in: `dmn-benchmarks`

Provides JMH microbenchmarks and reference model workloads comparing `DmnRuntime` vs `dmn-generator-java`. Uses DataFaker (`net.datafaker:datafaker`) to generate realistic input payloads and includes `ReferenceModelRegistry` for pluggable DMN model discovery (`credit-approval.dmn`, `traffic-violation.dmn`, `dq-field-validation.dmn`, `dq-cross-field-consistency.dmn`, `dq-scoring.dmn`).

### Reproducible internal benchmark baseline (2026-12-04, JDK 25.0.2+10-LTS, JMH 1.37)

Recorded on `feature/release-1.3` (`9850a94`, Windows x86_64, OpenJDK 25.0.2+10-LTS, single-threaded, `-bm thrpt -tu s -f 1 -wi 2 -i 3 -w 1s -r 1s`, machine-readable output in `docs/assets/jmh-baseline-1.3.json`). These figures are a bounded internal regression baseline, not a cross-vendor claim.

```bash
java -jar dmn-benchmarks/target/benchmarks.jar "(ScalarArithmeticBenchmark|TrafficViolationBenchmark|CreditApprovalBenchmark)" -bm thrpt -tu s -f 1 -wi 2 -i 3 -w 1s -r 1s -rf json -rff docs/assets/jmh-baseline-1.3.json
```

| Workload | `generatedDirect` (ops/s) | `generatedEndToEnd` (ops/s) | `interpreterCore` (ops/s) | Direct vs Interpreter |
| --- | ---: | ---: | ---: | ---: |
| **Traffic Violation** (decision table) | 3,436,967 | 2,914,120 | 572,490 | **6.0x** |
| **Credit Approval** (multi-decision DRG) | 1,770,670 | 1,416,573 | 326,013 | **5.4x** |
| **Scalar Arithmetic** (`age + 1`) | 7,992,201 | — | 3,690,361 | **2.2x** |

See [benchmark evidence plan](improvements/benchmark-evidence-and-scalability.md) for multi-threaded scalability methodology and limitations.


<a id="contents-section-15"></a>
## Opt-in: `dmn-models`

Provides structured multi-file DMN model directory suites (`loan-approval`, `order-fulfillment`, `discount-calculation`) and an in-memory Java streaming ingestion/resolution API (`DmnStreamBundle`, `DmnStreamResolver`) for streaming multi-file DMN models from ZIP archives, directory trees, classpath resources, and input stream maps without disk unpacking.


<a id="contents-section-16"></a>
## Standalone & Planned modules

- **Implemented standalone crate (`dmn-generator-rust`)**: Rust 2024 crate consuming portable `.dmnir` Protobuf artifacts (`v1.0` + legacy `v0`) without any JVM runtime dependency; verified at **3,437 / 3,437 (100.00%)** pinned official TCK cases, cross-language canonical-wire SHA-256 parity, and standalone offline tarball packaging (`tools/package_rust_generator.py`).
- **Planned modules**:

```text
dmn-generator-go
dmn-generator-cpp
```
