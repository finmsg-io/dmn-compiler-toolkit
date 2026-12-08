# DMN Compiler Toolkit

<!-- generated-toc:start -->
## Table of contents

- [Current implementation](#contents-section-1)
- [Design goals](#contents-section-2)
<!-- generated-toc:end -->

The DMN Compiler Toolkit is a performance-oriented compiler infrastructure for Decision Model and Notation (DMN).

It parses DMN XML once, creates an immutable protobuf semantic model, parses FEEL into protobuf AST nodes, performs semantic analysis, and lowers the validated model into an execution-oriented Runtime IR.

Start with the [architecture overview](architecture.md), review our verified [Java, Rust, Spark SQL & Flink SQL performance benchmarks](guides/performance-and-benchmarks.md), explore the [Apache Flink SQL Developer Guide](guides/flink-sql-developer-guide.md), [WebAssembly (`wasm32`) usage guide](guides/webassembly-guide.md), [LSP, VS Code & MCP server guide](guides/lsp-and-vscode-guide.md), and [toolkit assets and evidence](architecture/toolkit-assets-and-differentiators.md), or consult the normative
[architecture specification](architecture/architecture-spec.md) for the intended system, the
[ADR index](architecture/adr/generall-adr.md) for design rationale, the
[glossary](glossary.md) for shared terminology, and the
[Business Model Canvas & Strategy](https://github.com/finmsg-io/dmn-compiler-toolkit-business-model-canvas) for enterprise commercialization.

<a id="contents-section-1"></a>
## Current implementation

The repository contains an active multi-module Maven reactor. The canonical inventory and
module-specific limitations are maintained on the [modules page](modules.md); the
[capability maturity page](capabilities.md) distinguishes established, incubating, and planned
functionality. This page intentionally does not duplicate that inventory.

The implemented pipeline is:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    SRC["DMN 1.3/1.5/1.6 XML or .decision DSL"] --> Facade["DmnCompiler Facade / Model Resolver"]
    Facade --> Frontend["Definitions with FEEL text (DmnXmlReader / DmnDslReader)"]
    Frontend --> FeelParser["Definitions with parsed FEEL AST (DmnFeelParser)"]
    FeelParser --> SemAnalysis["Semantic-analysis result & diagnostics (DmnSemanticAnalyzer)"]
    SemAnalysis --> Lowerer["Immutable Runtime IR (RuntimeIrLowerer)"]
    Lowerer --> Optimizer["Static Optimizer Pass (dmn-optimizer)"]
    Optimizer --> DMNIR["Portable DMNIR Protobuf (.dmnir)"]
    Optimizer --> Interp["Process-local Interpreter (dmn-runtime)"]
    Optimizer --> JavaGen["Java / Spark SQL / gRPC Generators"]
    DMNIR --> RustGen["Standalone Rust Generator (dmn-generator-rust)"]
    DMNIR --> DmnExport["DMN 1.3/1.5/1.6 XML Exporter"]
```

Cross-model compilation, Runtime IR lowering, optimization, process-local interpretation, Java
generation, gRPC adapters, Spark SQL generation, multi-file model ingestion, the data-quality
corpus, TCK execution, and JMH benchmarks are implemented. Implementation does not by itself imply
public-production maturity or identical backend coverage; consult the
[capability maturity page](capabilities.md), [TCK conformance record](tck-conformance.md), and
[roadmap](roadmap.md) for the verified boundaries and current work.

All **7 execution backends** achieve **100.00% self-verified conformance (3,437 / 3,437 pinned official TCK cases each; 24,059 / 24,059 total executions, zero failures, errors or compilation blocks)** on official TCK revision `ce9dbb4fd378cd5e07f38282dd32ad253b22d940`:

- **Portable DMNIR Java (`dmnir -> java`)**: **3,437 / 3,437 (100.00%)** via `172` deduplicated `.dmnir` Protobuf artifacts + batch `javac`.
- **Standalone Rust (`dmnir -> rust`)**: **3,437 / 3,437 (100.00%)** across all `172` deduplicated `.dmnir` Protobuf artifacts with zero JVM dependency at runtime (also targeting WebAssembly via `--target wasm`).
- **Java Interpreter (`optimized-interpreter`)** & **Direct Generated Java (`optimized-generated-java`)**: **3,437 / 3,437 (100.00%)** each.
- **Spark SQL (`optimized-generated-sparksql-hybrid`)**: **3,437 / 3,437 native (100.00%, 0 fallback)**.
- **Generic gRPC (`optimized-generated-grpc`)**: **3,437 / 3,437 (100.00%)** over real HTTP/2 and binary Protobuf.
- **Model-specific Typed gRPC (`optimized-generated-typed-grpc`)**: **3,437 / 3,437 (100.00%)** across **3,540 completed typed RPCs** with zero unsupported cases or compilation blocks.

See the [TCK conformance record](tck-conformance.md) for full provenance, reproduction commands, and retained historical checkpoints.

<a id="contents-section-2"></a>
## Design goals

- Faithful DMN 1.5 model support
- Semantic model independent from XML implementation details
- Immutable protobuf messages between compiler stages
- Explicit depth-first passes using generated protobuf getters
- Structured, model-aware diagnostics
- Efficient Java code generation
- Extensible backend architecture
- Predictable runtime performance
