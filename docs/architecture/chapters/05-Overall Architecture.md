# Chapter 5 — Overall Architecture [IMPLEMENTATION-ALIGNED]

<!-- generated-toc:start -->
## Table of contents

- [5.1 Pipeline](#contents-section-1)
- [5.2 Implemented Transformations](#contents-section-2)
- [5.3 Representation Strategy](#contents-section-3)
- [5.4 Dependency Direction](#contents-section-4)
- [5.5 Implemented Semantic Analysis and Runtime Execution](#contents-section-5)
- [5.6 Runtime Boundary](#contents-section-6)
<!-- generated-toc:end -->


<a id="contents-section-1"></a>
## 5.1 Pipeline

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    SRC["DMN 1.3/1.5/1.6 XML or .decision DSL"] --> Facade["Compiler Facade & Model Resolver (dmn-compiler)"]
    Facade --> Frontend["Frontends (dmn-frontend-xml / dmn-frontend-dsl)"]
    Frontend --> Model["Semantic Model (dmn-protobuf)"]
    Model --> FeelParser["FEEL Parsing Pass (dmn-feel-parser)"]
    FeelParser --> Semantic["Whole-Model Semantic Analysis (dmn-semantic-analysis)"]
    Semantic --> RuntimeIr["Runtime IR Lowering & Static Optimizer (dmn-runtime-ir / dmn-optimizer)"]
    RuntimeIr --> DMNIR["Portable DMNIR v1.0 (dmn-ir-protobuf / dmn-ir-codec)"]
    RuntimeIr --> Interpreter["JVM Interpreter & Tracing (dmn-runtime)"]
    RuntimeIr --> JavaGen["Java / Spark SQL / Flink SQL / gRPC Generators"]
    DMNIR --> RustGen["Standalone Rust / Arrow FFI / WebAssembly (dmn-generator-rust)"]
    DMNIR --> XmlExport["DMN 1.3 / 1.5 / 1.6 XML Export"]
```

Each stage has a stable protobuf or IR input/output boundary and treats its input as immutable.

<a id="contents-section-2"></a>
## 5.2 Implemented Transformations

| Stage | Input | Output | Status |
| --- | --- | --- | --- |
| XML & `.decision` DSL frontends | DMN 1.3/1.5/1.6 XML or `.decision` DSL | `Definitions` with FEEL text | Implemented (`dmn-frontend-xml`, `dmn-frontend-dsl`) |
| FEEL parser | Semantic `Definitions` | copied `Definitions` with parsed FEEL AST | Implemented (`dmn-feel-parser`) |
| Semantic pipeline | parsed model set | typed models, persisted bindings, compilation order, diagnostics | Implemented (`dmn-semantic-analysis`) |
| Runtime IR lowerer & static optimizer | typed model set | immutable optimized `RuntimeModel` | Implemented (`dmn-runtime-ir`, `dmn-optimizer`) |
| Portable `DMNIR v1.0` codec & exporter | `RuntimeModel` / `.dmnir` | canonical SHA-256 `.dmnir`, Runtime IR, DMN 1.3/1.5/1.6 XML | Implemented (`dmn-ir-protobuf`, `dmn-ir-codec`, `dmn-compiler`) |
| Reference interpreter & tracing | `RuntimeModel` | `DmnEvaluationResult` / `DmnTracedEvaluationResult` | Implemented (`dmn-runtime`) |
| JVM, SQL & gRPC generators | `RuntimeModel` | Java classes, Spark SQL CTEs, Flink SQL CTEs, gRPC services | Implemented (`dmn-generator-java`, `sparksql`, `flinksql`, `dmn-grpc`) |
| Standalone Rust & WebAssembly | `.dmnir` `v1.0` | zero-crate Rust (`typed`, `arrow_ffi`) & `wasm32` binaries | Implemented (`dmn-generator-rust`) |
| TCK test runner | Pinned OMG DMN TCK (`3,437` cases) | per-case accounting across all 8 backends (`27,496 / 27,496`) | Implemented (`dmn-tck-runner`, 100.00% CL2 & CL3 pass) |

<a id="contents-section-3"></a>
## 5.3 Representation Strategy

The semantic and parsed compiler models share the same protobuf schema. Replaceable nodes use a `oneof`:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    text["Text representation"] --> parsed["Parsed representation"]
```

The XML frontend selects the text branch. `DmnFeelParser` creates a copied model and selects the parsed branch only for successfully parsed nodes. The original semantic model remains unchanged.

<a id="contents-section-4"></a>
## 5.4 Dependency Direction

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    TCK["dmn-tck-runner"] --> Comp["dmn-compiler"]
    TCK --> JavaGen["dmn-generator-java"]
    Comp --> Runtime["dmn-runtime"]
    JavaGen --> RuntimeIR["dmn-runtime-ir"]
    Runtime --> Semantic["dmn-semantic-analysis"]
    RuntimeIR --> Semantic
    Semantic --> Proto["dmn-protobuf"]
    Feel["dmn-feel-parser"] --> Proto
    Front["dmn-frontend-xml"] --> Proto
```

The parser and XML frontend are test-scoped dependencies of semantic-analysis and runtime integration tests; they are not production dependencies of the runtime or generated Java code.

<a id="contents-section-5"></a>
## 5.5 Implemented Semantic Analysis and Runtime Execution

Implemented:

- global input, decision, and BKM declarations
- requirement-aware decision scopes
- BKM parameter scopes
- sequential context-entry scopes
- FEEL name resolution
- structured item-definition property checks
- duplicate, ambiguous, unavailable, and unknown-name diagnostics
- named-type resolution and declared-type validation
- FEEL expression and boxed-expression type inference
- unary/binary operator and built-in function validation
- decision, decision-table, BKM, item-definition, and decision-service validation
- DRG dependency validation, cycle detection, and deterministic compilation order
- Runtime IR lowering for expressions, decision tables, boxed context entries,BKMs, and imports
- Process-local Runtime IR interpreter (`dmn-runtime`)
- Ahead-Of-Time Java source generator (`dmn-generator-java`)
- strict OMG DMN TCK CL2/CL3 accounting and conformance-recovery suite (`dmn-tck-runner`)

<a id="contents-section-6"></a>
## 5.6 Runtime Boundary

Runtime IR, `dmn-runtime`, and `dmn-generator-java` must remain strictly independent from XML, VTD-XML, ANTLR, source-text nodes, and frontend diagnostics.
