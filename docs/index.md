# DMN Compiler Toolkit

The **DMN Compiler Toolkit** is an open-source, multi-backend compiler for Decision Model and Notation (DMN 1.3 / 1.5 / 1.6).

It parses DMN XML or `.decision` DSL once into an immutable Protobuf semantic model, validates FEEL expressions and types, lowers to an execution-oriented Runtime IR, and emits portable `DMNIR v1.0` artifacts or native target code.

---

## Choose Your Path

Choose the question closest to your work in [Choose Your Path](choose-your-path.md), or start with a role guide:

- **Evaluate adoption & evidence:** [Assets & Evidence](architecture/toolkit-assets-and-differentiators.md) · [Business & IT Sponsors](guides/business-value-and-sponsors.md) · [Engineering Managers](guides/engineering-manager-guide.md)
- **Author, test & verify decisions:** [Authoring Tutorial](guides/decision-authoring-tutorial.md) · [`.decision` Language](dsl.md) · [Table Verification & Counterfactuals](guides/ortools-formal-verification-guide.md)
- **Embed in applications:** [Quickstart](getting-started.md) · [Java](guides/developer-guide.md) · [Rust & Arrow](guides/rust-generator-guide.md) · [WebAssembly](guides/webassembly-guide.md)
- **Run in data & streaming platforms:** [Spark SQL](guides/spark-sql-developer-guide.md) · [Flink SQL](guides/flink-sql-developer-guide.md) · [DuckDB SQL](guides/duckdb-sql-developer-guide.md) · [Microsoft KQL](guides/kql-developer-guide.md) · [Kafka Streams](guides/kafka-streams-developer-guide.md)
- **Review architecture & tooling:** [Architecture Overview](architecture.md) · [Portable DMNIR (v1.0)](dmnir.md) · [VS Code & LSP](guides/lsp-and-vscode-guide.md) · [MCP & Workbench](guides/mcp-server-tutorial.md)

---

## Compilation Pipeline

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    SRC["DMN 1.3/1.5/1.6 XML, .decision DSL, or KQL Import"] --> Compiler["DmnCompiler / Multi-File Resolver"]
    Compiler --> Frontend["Semantic Model & FEEL AST"]
    Frontend --> SemAnalysis["Semantic Analysis & Diagnostics"]
    SemAnalysis --> IR["Immutable Runtime IR & Static Optimizer"]

    IR --> DMNIR["Portable Artifact: DMNIR v1.0 (.dmnir)"]
    IR --> Verifier["Optional Verifier: OR-Tools CP-SAT (separate from dmn-runtime)"]

    subgraph CodeGen["Code & Query Generators"]
        JavaGen["Java Source (dmn-generator-java)"]
        SqlGen["Pure-CTE SQL: Spark SQL, Flink SQL, DuckDB SQL"]
        KqlGen["Microsoft KQL (ADX / Fabric / Sentinel)"]
        RustGen["Standalone Rust, Arrow FFI & WebAssembly (wasm32)"]
        XmlExp["DMN 1.3 / 1.5 / 1.6 XML Export"]
    end

    subgraph RuntimeInt["In-Process Runtimes & Stream Integrations"]
        Interp["Java Interpreter (dmn-runtime)"]
        Kafka["Apache Kafka Streams 4.x (dmn-integration-kafka-streams)"]
    end

    subgraph ServiceAdapters["Service & Tooling Adapters"]
        Grpc["Generic & Typed gRPC (dmn-grpc)"]
        DevTools["CLI (dmnc), LSP 3.17, VS Code & 17-Tool MCP Server"]
    end

    IR --> JavaGen
    IR --> SqlGen
    IR --> KqlGen
    IR --> Interp
    IR --> Kafka
    IR --> Grpc
    IR --> DevTools
    DMNIR --> RustGen
    DMNIR --> XmlExp
```

---

## Conformance, Compatibility & Measured Performance

Authoritative counts, methodology, and reproduction commands are maintained in dedicated evaluation records:

- **[DMN Conformance](tck-conformance.md):** Pinned OMG DMN TCK CL2/CL3 suite (`3,439` cases, revision `83608b156ec261462f55d9826ea11bc44f3d9c7d`). **10** backends pass `3,439 / 3,439` (`100.00%`) live execution (`34,390 / 34,390` outcomes, including DuckDB SQL live on embedded `jdbc:duckdb:`); **Microsoft KQL** lowers `3,439 / 3,439` (`100.00%`) with live Docker Kustainer forward and round-trip parity tests.
- **[Supported Targets & Compatibility](architecture/backend-parity-matrix.md):** Exact feature scope, numeric precision, and execution boundaries across all 11 backends.
- **[Performance & Methodology](guides/performance-and-benchmarks.md):** Measured JMH, standalone Rust (`68.99M–263.2M ops/s`), Arrow FFI, Spark SQL, Flink SQL, and Kafka Streams benchmark results with host configuration and reproduction commands.
- **[Capability Maturity](capabilities.md) & [Module Catalogue](modules.md):** Evidence-backed maturity status for every module, CLI command, and tooling surface, plus the ISO 20022 `pacs.008` payment sanctions example in `examples/sanctions-triage/`.
