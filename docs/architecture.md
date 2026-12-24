# Architecture

Last reviewed: 2026-12-19 (`v1.5.2`)

<!-- generated-toc:start -->
## Table of contents

- [Implemented architecture](#contents-section-1)
- [Stage boundaries](#contents-section-2)
- [Core rules](#contents-section-8)
<!-- generated-toc:end -->

The normative, detailed design is maintained in the
[architecture specification](architecture/architecture-spec.md) and [backend parity matrix](architecture/backend-parity-matrix.md). This page is the
short implementation-oriented overview. Accepted decisions and their rationale are indexed in
the [ADR guide](architecture/adr/generall-adr.md), and project terminology is defined by the
[glossary](glossary.md).

<a id="contents-section-1"></a>
## Implemented architecture

The toolkit is a staged, multi-backend compiler rather than an XML-centric interpreter.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    SRC["DMN 1.3/1.5/1.6 XML or .decision DSL"] --> Facade["DmnModelResolver & DmnCompiler Facade"]
    Facade --> Frontend["Frontends (VTD-XML / ANTLR4 DSL)"]
    Frontend --> ProtoModel["Immutable Protobuf Semantic Model"]
    ProtoModel --> FeelPass["FEEL Parser (ANTLR4)"]
    FeelPass --> SemanticAnalysis["Whole-Model-Set Semantic Analysis"]
    SemanticAnalysis --> Lowerer["Runtime IR Lowering & Static Optimizer"]
    Lowerer --> DMNIR["Portable DMNIR v1.0 (.dmnir + SHA-256)"]
    Lowerer --> Interpreter["JVM Interpreter & Tracing (dmn-runtime)"]
    Lowerer --> JavaGen["Java Generator (dmn-generator-java)"]
    Lowerer --> SqlGen["Spark SQL & Flink SQL CTE Generators"]
    Lowerer --> KafkaInt["Apache Kafka Streams 4.x (dmn-integration-kafka-streams)"]
    Lowerer --> GrpcGen["Generic & Typed gRPC (dmn-grpc / native)"]
    DMNIR --> RustGen["Standalone Rust / Arrow FFI / WebAssembly"]
    DMNIR --> XmlExport["DMN 1.3 / 1.5 / 1.6 XML Export"]
```

**21 default Maven reactor modules**, the standalone zero-JVM **Rust/WebAssembly crate** (`dmn-generator-rust`), and editor/MCP tooling (`editors/vscode`, `editors/mcp-app`) implement this pipeline end to end, verified at **3,439 / 3,439 (100.00%)** pinned official OMG DMN TCK conformance across all **11 execution backends** (`37,829 / 37,829` outcomes).

<a id="contents-section-2"></a>
## Stage boundaries

<a id="contents-section-3"></a>
### Frontends (`dmn-frontend-xml`, `dmn-frontend-dsl`)

- **`dmn-frontend-xml`:** Maps DMN 1.3 / 1.5 / 1.6 XML to and from the canonical Protobuf semantic model using VTD-XML, preserving FEEL text, scoped QName type namespaces, imports, documentation/extensions, and optional source locations.
- **`dmn-frontend-dsl`:** ANTLR4-backed `.decision` authoring DSL parser, comment-preserving canonical formatter (`DmnDslFormatter`), UTF-16 `SourceSpan` / `FeelSourceMap` tracker, and `.dmn`/`.dmnir` → `.decision` emitter (`DmnDslEmitter`), lowering into the exact same Protobuf semantic model.

<a id="contents-section-4"></a>
### Semantic model (`dmn-protobuf`)

Uses generated Protobuf messages as the canonical representation. Replaceable nodes use text/parsed `oneof` branches.

<a id="contents-section-5"></a>
### FEEL parser (`dmn-feel-parser`)

Uses ANTLR4 and `FeelAstBuilder` to create Protobuf AST nodes. `DmnFeelParser` traverses the model depth-first with generated getters, keeps the input immutable, and provides model-path diagnostics.

<a id="contents-section-6"></a>
### Semantic analysis (`dmn-semantic-analysis`)

Creates requirement-aware scopes, resolves local and imported symbols/types, validates and infers FEEL types, validates dependencies and cycles, and exposes deterministic bindings and compilation order.

### Runtime IR, Optimizer & Interpreter (`dmn-runtime-ir`, `dmn-optimizer`, `dmn-runtime`)

- **`dmn-runtime-ir`:** Lowers validated semantic models into compact, immutable Runtime IR with integer references and deterministic slot layouts.
- **`dmn-optimizer`:** Applies constant folding, algebraic simplification, and decision-table rule pruning passes before execution or code generation.
- **`dmn-runtime`:** Evaluates Runtime IR in-memory without XML, ANTLR, or Protobuf dependencies, with default-deny `ExternalJavaPolicy` and optional zero-overhead-when-disabled execution tracing (`evaluateWithTrace`).

### Portable DMNIR (`dmn-ir-protobuf`, `dmn-ir-codec`)

Defines the frozen **`DMNIR v1.0`** Protobuf contract ([ADR-0026](architecture/adr/adr-0026-structured-portable-dmnir.md), [ADR-0027](architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)), bounded wire verification, fail-closed capability checks, and bit-for-bit Java ↔ Rust canonical-wire SHA-256 digesting.

### Compiler facade, CLI & Policy Diff (`dmn-compiler`)

Owns `DmnCompiler`, `DmnCompiledModel`, resolver-independent source loading (`FilesystemDmnModelResolver`, `ClasspathDmnModelResolver`, `InMemoryDmnModelResolver`), DMNIR producer/adapter/XML exporter, inline test runner, Decision Scenario Synthesizer, bounded policy replay diff (`DmnPolicyDiff`), and the standalone `dmnc` CLI (JVM and GraalVM Native Image).

### Code generators & Execution Backends

- **Java (`dmn-generator-java`):** Zero-reflection Java source code generation with hoisted constant/type pools and demand-driven sub-DAG entrypoints.
- **Apache Spark SQL (`dmn-generator-sparksql`), Apache Flink SQL (`dmn-generator-flinksql`), Microsoft KQL (`dmn-generator-kql`), & DuckDB SQL (`dmn-generator-duckdb`):** 100% native zero-UDF SQL/KQL generators (`0` fallback across all `3,439` TCK cases each).
- **Optional OR-Tools CP-SAT Formal Verifier (`dmn-verifier-ortools`):** Mathematical completeness/overlap/dead-rule proofs, minimal counterfactuals, and dynamic threshold calibration with zero runtime bloat ([ADR-0030](architecture/adr/adr-0030-ortools-cpsat-formal-verifier.md)).
- **Apache Kafka Streams `4.x` (`dmn-integration-kafka-streams`):** In-process `FixedKeyProcessorSupplier`, lossless JSON/Protobuf/Avro serde, `dmn.outcome/1` envelope, and pluggable runtimes (`Generated Java`, atomic hot-reload `DmnRuntime`, pure-Java Chicory WASM, Linux Panama FFM Rust `cdylib`; `3,439 / 3,439` TCK verified).
- **gRPC (`dmn-grpc`):** Generic and strongly-typed Protobuf/gRPC service adapters plus GraalVM native `dmn-grpc-native` sidecar.
- **Standalone Rust, Arrow FFI & WebAssembly (`dmn-generator-rust`):** Zero-JVM, zero-crate Rust codegen from `.dmnir`, `pub mod typed`, zero-copy Apache Arrow C Data Interface (`arrow_ffi`), and standalone `wasm32` (`--target wasm`).

### Authoring, IDE & Agentic Tooling (`dmn-lsp`, `editors/vscode`, `editors/mcp-app`)

Pure-Java LSP 3.17 server powering the VS Code extension (`.vsix`) and a workspace-sandboxed **17-tool** MCP server (`--mcp`) with the interactive **DMN Workbench** MCP App (`ui://dmn/workbench.html`).

### Verification & Benchmarks (`dmn-tck`, `dmn-tck-runner`, `dmn-benchmarks`, `dmn-smoke-test`)

Opt-in TCK runner verifying all **11 execution backends** (`3,439 / 3,439` each), JMH/cross-provider benchmarks, and downstream consumer isolation smoke tests.

<a id="contents-section-8"></a>
## Core rules

1. XML-specific code remains in `dmn-frontend-xml`.
2. Compiler passes consume generated Protobuf contracts.
3. Every pass treats its input as immutable.
4. Traversal uses generated getters instead of Protobuf reflection.
5. Diagnostics identify the semantic-model path and source location where available.
6. Runtime and generated code must not depend on XML or ANTLR.
