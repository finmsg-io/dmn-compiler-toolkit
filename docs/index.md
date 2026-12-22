# DMN Compiler Toolkit

[![OMG DMN TCK](https://img.shields.io/badge/OMG%20DMN%20TCK-100%25%20(11%20Backends)-16a34a)](tck-conformance.md)
[![DuckDB SQL](https://img.shields.io/badge/DuckDB%20SQL-100%25%20Native-fff000?logo=duckdb&logoColor=black)](guides/duckdb-sql-developer-guide.md)
[![Microsoft KQL](https://img.shields.io/badge/Microsoft%20KQL-100%25%20Native-0078d4?logo=microsoftazure&logoColor=white)](guides/kql-developer-guide.md)
[![Apache Spark SQL](https://img.shields.io/badge/Apache%20Spark%20SQL-100%25%20Native-e25a1c?logo=apachespark&logoColor=white)](guides/spark-sql-developer-guide.md)
[![Apache Flink SQL](https://img.shields.io/badge/Apache%20Flink%20SQL-100%25%20Native-e6526f?logo=apacheflink&logoColor=white)](guides/flink-sql-developer-guide.md)
[![Apache Kafka Streams](https://img.shields.io/badge/Kafka%20Streams%204.x-100%25%20TCK-231f20?logo=apachekafka&logoColor=white)](guides/kafka-streams-developer-guide.md)
[![Rust & WASM](https://img.shields.io/badge/Rust%20%26%20WASM-Zero--Crate-dea584?logo=rust&logoColor=black)](guides/rust-generator-guide.md)
[![MCP Server](https://img.shields.io/badge/MCP%20Server-17%20Tools%20%2B%20Workbench-7c3aed)](guides/mcp-server-tutorial.md)

The **DMN Compiler Toolkit** is an open-source, multi-backend compiler for Decision Model and Notation (DMN 1.3 / 1.5 / 1.6).

Instead of interpreting XML at request time, it parses DMN XML or `.decision` DSL once into an immutable Protobuf semantic model, validates FEEL expressions and types, lowers to an execution-oriented Runtime IR, and emits portable artifacts (`DMNIR v1.0`) or zero-UDF native target code.

---

## Choose Your Path

See the full [Choose Your Path](choose-your-path.md) guide, or jump directly by role:

| Role | Start Here |
| --- | --- |
| **Business & IT Sponsors** | [Assets & Evidence](architecture/toolkit-assets-and-differentiators.md) · [Business Value & Adoption](guides/business-value-and-sponsors.md) · [Performance & Methodology](guides/performance-and-benchmarks.md) |
| **Engineering Manager** | [Engineering Manager Guide](guides/engineering-manager-guide.md) · [Capability Maturity](capabilities.md) · [Roadmap](roadmap.md) |
| **DMN Modeler & Analyst** | [Authoring Tutorial](guides/decision-authoring-tutorial.md) · [`.decision` Language](dsl.md) · [Table Verification & Counterfactuals](guides/ortools-formal-verification-guide.md) · [Test Data & Load Generation](guides/test-data-generation-guide.md) |
| **Java / JVM Developer** | [Quickstart](getting-started.md) · [Java Developer Guide](guides/developer-guide.md) · [CLI & Native Installation](guides/graalvm-native-guide.md) |
| **Rust & WebAssembly Developer** | [Rust & Arrow Guide](guides/rust-generator-guide.md) · [WebAssembly (`wasm32`)](guides/webassembly-guide.md) · [Live WASM Playground](playground.md) |
| **Data, Streaming & Security Engineer** | [Spark SQL](guides/spark-sql-developer-guide.md) · [Flink SQL](guides/flink-sql-developer-guide.md) · [Microsoft KQL](guides/kql-developer-guide.md) · [DuckDB SQL](guides/duckdb-sql-developer-guide.md) · [Kafka Streams](guides/kafka-streams-developer-guide.md) |
| **Enterprise Architect** | [Enterprise Architect Guide](guides/architect-guide.md) · [Architecture Overview](architecture.md) · [Portable DMNIR (v1.0)](dmnir.md) · [Supported Targets & Compatibility](architecture/backend-parity-matrix.md) |
| **IDE & AI Tooling Integrator** | [VS Code Plugin Tutorial](guides/vscode-plugin-tutorial.md) · [LSP & VS Code Extension](guides/lsp-and-vscode-guide.md) · [MCP & Workbench (17 Tools)](guides/mcp-server-tutorial.md) · [Codex Setup](guides/codex-mcp-setup.md) |

---

## Compilation Pipeline

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    SRC["DMN 1.3/1.5/1.6 XML, .decision DSL, or KQL Import"] --> Facade["DmnCompiler / Multi-File Resolver"]
    Facade --> Frontend["Semantic Model (DmnXmlReader / DmnDslReader)"]
    Frontend --> FeelParser["FEEL AST (DmnFeelParser)"]
    FeelParser --> SemAnalysis["Semantic Analysis & Diagnostics"]
    SemAnalysis --> Lowerer["Immutable Runtime IR"]
    Lowerer --> Optimizer["Static Optimizer Pass"]
    Optimizer --> DMNIR["Portable DMNIR v1.0 (.dmnir)"]
    Optimizer --> Interp["Java Interpreter (dmn-runtime)"]
    Optimizer --> JavaGen["Java / Spark SQL / Flink SQL / Microsoft KQL / DuckDB SQL / Kafka Streams / gRPC"]
    Optimizer --> OrTools["Optional Formal Verifier & Counterfactuals (OR-Tools CP-SAT)"]
    DMNIR --> RustGen["Standalone Rust / Arrow FFI / WebAssembly (wasm32)"]
    DMNIR --> DmnExport["DMN 1.3/1.5/1.6 XML Export"]
```

---

## Key Assets & Verified Evidence

Every capability follows **artifact → evidence → boundary**. Authoritative counts and reproduction commands live in [Capability Maturity](capabilities.md), [Module Catalogue](modules.md), and [DMN Conformance](tck-conformance.md).

- **11-Backend OMG DMN TCK Conformance (`3,439 / 3,439` each; `37,829 / 37,829` total):** Verified on pinned TCK revision `83608b156ec261462f55d9826ea11bc44f3d9c7d` across Java interpreter, generated Java, portable DMNIR Java, standalone Rust, Spark SQL (`0` fallback), Flink SQL (`0` fallback), Microsoft KQL (`0` fallback), DuckDB SQL (`0` fallback), Apache Kafka Streams `4.x`, generic gRPC, and typed gRPC.
- **Portable Intermediate Representation (`DMNIR v1.0`):** Frozen Protobuf wire contract ([ADR-0027](architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)) with bit-for-bit Java ↔ Rust canonical SHA-256 parity and lossless DMN 1.3 / 1.5 / 1.6 XML export (`10,317 / 10,317` round-trip executions).
- **Zero-UDF Native SQL & Bi-Directional KQL Governance:** Pure-CTE Spark SQL, Flink SQL, DuckDB SQL (`read_json_auto` local Parquet/JSONL replay), and Microsoft KQL (ADX / Fabric / Sentinel) plus KQL-to-DMN reverse lifting (`dmnc import --from kql --verify-cpsat` / `dmn_import_kql`).
- **Formal Verification, Counterfactuals & Threshold Calibration (`dmn-verifier-ortools`):** Exact Google OR-Tools CP-SAT proofs for completeness, overlap freedom, and dead rules (`dmn_prove_table_health`), minimal counterfactual explanations (`dmnc counterfactual --solver cp-sat`, `dmn_counterfactual`), and fraud threshold calibration (`dmn_calibrate_thresholds`) with zero runtime bloat.
- **Developer, Testing & Agentic Tooling:** `.decision` Authoring DSL with inline tests, scenario synthesis, deterministic performance load generation (`dmnc loadgen --target kafka|spark|flink|kql|duckdb|grpc`), GraalVM Native `dmnc` CLI, VS Code extension with live KQL/SQL preview, and a workspace-sandboxed **17-tool** MCP server + interactive DMN Workbench.
- **Turnkey Financial Showcase:** `examples/sanctions-triage/` (ISO 20022 `pacs.008` real-time payment sanctions triage with inline tests, counterfactuals, multi-target compilation, and load generation).
