# DMN Compiler Toolkit

The **DMN Compiler Toolkit** is an open-source, multi-backend compiler for Decision Model and Notation (DMN 1.3 / 1.5 / 1.6).

Instead of interpreting XML at request time, it parses DMN XML or `.decision` DSL once into an immutable Protobuf semantic model, validates FEEL expressions and types, lowers to an execution-oriented Runtime IR, and emits portable artifacts or native target code.

---

## Choose Your Path

| Role | Start Here |
| --- | --- |
| **Business & IT Sponsors** | [Business Value & IT Sponsors](guides/business-value-and-sponsors.md) · [Performance & Benchmarks](guides/performance-and-benchmarks.md) |
| **Engineering Manager** | [Engineering Manager Guide](guides/engineering-manager-guide.md) · [Capability Maturity](capabilities.md) · [User Manual](guides/user-manual.md) |
| **DMN Modeler & Analyst** | [Modeler & Analyst Guide](guides/modeler-guide.md) · [Authoring DSL (`.decision`)](dsl.md) · [VS Code Plugin Tutorial](guides/vscode-plugin-tutorial.md) |
| **Java / JVM Developer** | [Getting Started](getting-started.md) · [Java Developer Guide](guides/developer-guide.md) · [GraalVM Native & `dmnc` CLI](guides/graalvm-native-guide.md) |
| **Rust & WebAssembly Developer** | [Standalone Rust Generator](guides/rust-generator-guide.md) · [WebAssembly (`wasm32`) Guide](guides/webassembly-guide.md) · [Live WASM Playground](playground.md) |
| **Data & Streaming Engineer** | [Apache Spark SQL Guide](guides/spark-sql-developer-guide.md) · [Apache Flink SQL Guide](guides/flink-sql-developer-guide.md) · [Apache Kafka Streams Guide](guides/kafka-streams-developer-guide.md) · [Microsoft KQL Guide](guides/kql-developer-guide.md) · [Performance & Benchmarks](guides/performance-and-benchmarks.md) |
| **Enterprise Architect** | [Enterprise Architect Guide](guides/architect-guide.md) · [Architecture Overview](architecture.md) · [Backend Capability Matrix](architecture/backend-parity-matrix.md) |
| **IDE & AI Tooling Integrator** | [LSP & VS Code Extension](guides/lsp-and-vscode-guide.md) · [MCP Server & Workbench Tutorial](guides/mcp-server-tutorial.md) · [Portable DMNIR (v1.0)](dmnir.md) |

---

## Compilation Pipeline

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    SRC["DMN 1.3/1.5/1.6 XML or .decision DSL"] --> Facade["DmnCompiler / Multi-File Resolver"]
    Facade --> Frontend["Semantic Model (DmnXmlReader / DmnDslReader)"]
    Frontend --> FeelParser["FEEL AST (DmnFeelParser)"]
    FeelParser --> SemAnalysis["Semantic Analysis & Diagnostics"]
    SemAnalysis --> Lowerer["Immutable Runtime IR"]
    Lowerer --> Optimizer["Static Optimizer Pass"]
    Optimizer --> DMNIR["Portable DMNIR v1.0 (.dmnir)"]
    Optimizer --> Interp["Java Interpreter (dmn-runtime)"]
    Optimizer --> JavaGen["Java / Spark SQL / Flink SQL / Microsoft KQL / Kafka Streams / gRPC"]
    Optimizer --> OrTools["Optional Formal Verifier (OR-Tools CP-SAT)"]
    DMNIR --> RustGen["Standalone Rust & WebAssembly (wasm32)"]
    DMNIR --> DmnExport["DMN 1.3/1.5/1.6 XML Export"]
```

---

## Verified Assets & Boundaries

We aim to keep claims grounded in reproducible test evidence rather than marketing estimates. For exact scope boundaries and maturity levels, see [Capability Maturity](capabilities.md), [Modules](modules.md), and [TCK Conformance](tck-conformance.md).

- **Official OMG DMN TCK Conformance (`3,439 / 3,439`):** Verified on pinned TCK revision `83608b156ec261462f55d9826ea11bc44f3d9c7d` across all **11 execution backends**: Java interpreter, direct generated Java, portable DMNIR Java, standalone Rust (`evaluate(&BTreeMap)`), Spark SQL (`0` fallback), Flink SQL (`0` fallback), Microsoft KQL (`0` fallback), DuckDB SQL (`0` fallback), Apache Kafka Streams `4.x`, generic gRPC, and typed gRPC. See [TCK Conformance](tck-conformance.md) for exact accounting.
- **Formal Verification & Optimization (Optional `dmn-verifier-ortools`):** Exact Google OR-Tools CP-SAT completeness/overlap/dead-rule proofs with concrete counterexamples, L0+L1 optimal multi-decision counterfactuals (`dmnc counterfactual --solver cp-sat`), 100%-coverage DRG witness synthesis, and dynamic fraud threshold calibration — with zero impact on `dmn-runtime`.
- **Portable Intermediate Representation (`DMNIR v1.0`):** Stable Protobuf wire format with canonical-wire SHA-256 parity between Java and Rust, plus lossless DMN 1.3 / 1.5 / 1.6 XML export.
- **Measured Performance:** Verified JMH and native benchmark suites across Small, Medium, and OMG Ch. 11 Loan Origination tiers — see [Performance & Benchmarks](guides/performance-and-benchmarks.md) for host details, methodology, and scope limits.
- **Authoring, Preview & AI Tooling:** Human-friendly `.decision` DSL with inline tests, scenario synthesis, deterministic performance load generation (`dmnc loadgen`), and KQL-to-DMN reverse lifting (`dmnc import --from kql --verify-cpsat`), `dmnc` CLI (JVM and GraalVM native), `dmn-lsp` VS Code extension with live KQL / SQL preview and `✓ Prove Table Health` CodeLens, and a workspace-sandboxed **17-tool** MCP server with an interactive DMN Workbench.

For normative design details, see the [Architecture Specification](architecture/architecture-spec.md), [Toolkit Assets & Evidence](architecture/toolkit-assets-and-differentiators.md), [ADR Index](architecture/adr/generall-adr.md), [Glossary](glossary.md), and [Roadmap](roadmap.md).
