# DMN Compiler Toolkit

## Architecture Specification

**Version 3.3 — Release `1.7.0` implementation architecture (`100.00%` self-verified TCK conformance across 11 backends)**

Related normative material:

- [Glossary](../glossary.md) — shared terminology and acronyms.
- [ADR guide and index](adr/generall-adr.md) — accepted decisions (`ADR-0001` through `ADR-0030`) and their rationale.
- [TCK conformance record](../tck-conformance.md) — pinned `3,439`-case 11-backend verification evidence (`34,390 / 34,390` live execution outcomes across 10 backends + `3,439 / 3,439` pure KQL lowering with live Docker Kustainer parity).

### Portable Representation (`DMNIR v1.0`)

Per [ADR-0026](adr/adr-0026-structured-portable-dmnir.md) and [ADR-0027](adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md), the toolkit standardizes on one authoritative typed, resolved, structured Protobuf intermediate representation (**`DMNIR v1.0`**) with portable interchange metadata and canonical-wire SHA-256 digesting:

- `dmn-ir-protobuf` defines the `DMNIR v1.0` Protobuf schema (while retaining backward-compatible decoding for `1.2.0` `v0` `0.0`–`0.11` profiles).
- `dmn-ir-codec` enforces bounded wire decoding, ascending-tag canonicalization, SHA-256 digest verification, and fail-closed semantic graph validation.
- `DmnIrScalarProducer`, `DmnIrRuntimeAdapter`, and `DmnIrScalarDmnExporter` provide lossless `.decision`/DMN XML → `.dmnir` → Runtime IR / DMN `1.3`/`1.5`/`1.6` XML round-trips (`3,439 / 3,439` verified across all `172` TCK artifacts).
- `dmn-generator-rust` consumes `.dmnir` directly with zero JVM dependency, verifying bit-for-bit identical canonical-wire SHA-256 digests against Java across all golden vectors and emitting native Rust (`pub mod typed`, `pub mod arrow_ffi`) or WebAssembly (`--target wasm`, `pub mod wasm_abi`).

## Document status

Last reviewed: **2026-12-25** (reflecting `v1.7.0`).

Status labels:

- **IMPLEMENTED** — present in the codebase and covered by automated tests
- **PARTIAL** — implemented for a defined subset
- **FUTURE** — architectural target without an active implementation

<a id="most-important-requirements"></a>
## Most important requirements

> **Review status: UNREVIEWED PROPOSAL.** These are candidate architectural requirements. They
> become normative only after review; current implementation status is determined by code, tests,
> and the linked implementation-aligned chapters.

| ID | Requirement | Primary detail |
| --- | --- | --- |
| AR-001 | Models accepted by semantic analysis must have explicitly defined observable behavior or be rejected before execution. | [Compiler passes](./chapters/16-Compiler%20Passes.md), [testing](./chapters/20-Testing%20Strategy.md) |
| AR-002 | Identical sources, options, and supported toolchain versions must produce deterministic ordering, diagnostics, Runtime IR, and generated artifacts. | [ADR-0011](adr/adr-0011-deterministic-compilation.md) |
| AR-003 | Runtime execution and generated backends must not depend on DMN XML, ANTLR, or semantic protobuf traversal. | [ADR-0008](adr/adr-0008-runtime-without-xml-knowledge.md), [Runtime IR](./chapters/12-Runtime%20IR.md) |
| AR-004 | Compiler stages must treat their inputs as immutable and return explicit result contracts. | [ADR-0005](adr/adr-0005-immutable-intermediate-representations.md) |
| AR-005 | Diagnostics must carry stable phase, severity, code, source/model identity, path, and location where available. | [ADR-0012](adr/adr-0012-diagnostics-as-first-class-objects.md), [failure model](./chapters/24-Failure%20Model%20and%20Resilience.md) |
| AR-006 | Root models and transitive imports must compile through resolver-independent, deterministic, confined source-loading policies. | [System context](./chapters/04-System%20Context%20and%20External%20Interfaces.md), [security](./chapters/23-Security%20and%20Trust%20Boundaries.md) |
| AR-007 | The interpreter and generated backends must share Runtime IR semantics and pass the same observable-behavior corpus. | [Runtime IR](./chapters/12-Runtime%20IR.md), [testing](./chapters/20-Testing%20Strategy.md) |
| AR-008 | XML, FEEL, model graphs, host values, and evaluation must have configurable deterministic resource limits. | [Security](./chapters/23-Security%20and%20Trust%20Boundaries.md), [failure model](./chapters/24-Failure%20Model%20and%20Resilience.md) |
| AR-009 | Public callers must address models, inputs, and decisions by stable external identities rather than compiler-assigned slots. | [Public API](./chapters/09-Public%20API.md) |
| AR-010 | Public APIs, semantic protobuf, Runtime IR persistence, generated Java, diagnostics, and generated Protobuf contracts must have separate explicit compatibility policies. | [Data lifecycle and compatibility](./chapters/25-Data%20Lifecycle%20Caching%20and%20Compatibility.md), [ADR-0025](adr/adr-0025-runtime-ir-persistence-and-compatibility-boundary.md) |
| AR-011 | Performance claims and optimizations must be supported by reproducible benchmarks without weakening semantic parity. | [Performance](./chapters/21-Performance.md) |
| AR-012 | Production module dependencies must remain acyclic and point toward lower-level contracts; compiler orchestration stays above the stages it coordinates. | [Maven modules](./chapters/07-Maven%20Modules.md), [ADR-0014](adr/adr-0014-maven-multi-module-architecture.md) |

Current modules (**18 Maven reactor modules** + standalone Rust/Wasm crate + opt-in verification/benchmark modules):

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    Root["dmn-compiler-toolkit"] --> Core
    Root --> Backends
    Root --> Tooling

    subgraph Core["Core Pipeline & IR"]
        Proto["dmn-protobuf"]
        Portable["dmn-ir-protobuf (DMNIR v1.0)"]
        Codec["dmn-ir-codec (SHA-256 & verification)"]
        FrontXml["dmn-frontend-xml"]
        FrontDsl["dmn-frontend-dsl (.decision DSL)"]
        Feel["dmn-feel-parser"]
        Sem["dmn-semantic-analysis"]
        IR["dmn-runtime-ir"]
        Runtime["dmn-runtime (Interpreter + Tracing)"]
        Opt["dmn-optimizer"]
        Comp["dmn-compiler (CLI + Diff + Synthesizer)"]
    end

    subgraph Backends["Execution & Codegen Backends"]
        JavaGen["dmn-generator-java"]
        SparkGen["dmn-generator-sparksql"]
        FlinkGen["dmn-generator-flinksql"]
        KqlGen["dmn-generator-kql"]
        DuckGen["dmn-generator-duckdb"]
        KafkaInt["dmn-integration-kafka-streams"]
        Grpc["dmn-grpc (+ dmn-grpc-native)"]
        RustGen["dmn-generator-rust (Native + Arrow + Wasm)"]
    end

    subgraph Tooling["IDE, MCP & Verification"]
        Lsp["dmn-lsp (LSP 3.17 + 17-tool MCP)"]
        OrTools["dmn-verifier-ortools (CP-SAT)"]
        Smoke["dmn-smoke-test"]
        TCK["dmn-tck / dmn-tck-runner (opt-in)"]
        Bench["dmn-benchmarks / dmn-models (opt-in)"]
    end
```

Current executable compiler path:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    SRC["DMN 1.3/1.5/1.6 XML or .decision DSL"] --> Facade["DmnModelResolver / DmnCompiler Facade"]
    Facade --> Reader["DmnXmlReader (VTD-XML) / DmnDslReader (ANTLR4)"]
    Reader --> Parser["DmnFeelParser (ANTLR4)"]
    Parser --> Analyzer["DmnSemanticPipeline / DmnModelSetSemanticAnalyzer"]
    Analyzer --> Lowerer["RuntimeIrLowerer + DmnOptimizer"]
    Lowerer --> DMNIR["Portable DMNIR v1.0 (.dmnir)"]
    Lowerer --> Interp["DmnRuntime (Interpreter + Tracing)"]
    Lowerer --> JavaGen["DmnJavaGenerator / Spark SQL / Flink SQL / Kafka Streams / gRPC"]
    DMNIR --> RustGen["dmn-generator-rust (Native / Arrow FFI / Wasm)"]
    DMNIR --> Export["DmnIrScalarDmnExporter (DMN 1.3/1.5/1.6 XML)"]
```

All core compiler stages — XML, `.decision` DSL, and KQL-to-DMN frontends, ANTLR4 FEEL parsing, cross-model semantic analysis, immutable Runtime IR lowering, static optimization (`dmn-optimizer`), portable `DMNIR v1.0` encoding/verification, DMN XML synthesis, process-local interpretation with optional execution tracing (`evaluateWithTrace`), Java code generation, pure-CTE Apache Spark SQL, Apache Flink SQL, Microsoft KQL, and DuckDB SQL generation (`0` fallback), Apache Kafka Streams `4.x` integration (`dmn-integration-kafka-streams`), optional Google OR-Tools CP-SAT formal verification and counterfactual solving (`dmn-verifier-ortools`), generic/typed gRPC adapters (`dmn-grpc` + `dmn-grpc-native`), standalone Rust/Arrow/WebAssembly generation, LSP/VS Code tooling, bounded **17-tool** MCP server + DMN Workbench, Decision Scenario Synthesizer, deterministic load generation (`dmnc loadgen`), bounded policy replay diff (`DmnPolicyDiff`, `dmnc diff`, `dmn_diff_policy`), and the **11-backend** TCK runner — are **IMPLEMENTED** and verified. Go, C++, and ONNX remain deferred per [ADR-0028](adr/adr-0028-release-1-5-capability-and-topology-decision.md).

## Table of contents

Core section: [Most important requirements](#most-important-requirements)

### Part I: Vision, Context & Architectural Principles
1. [Vision](./chapters/01-Vision.md)
2. [Architecture Principles](./chapters/02-Architecture%20Principles.md)
3. [Stakeholders and Quality Attributes](./chapters/03-Stakeholders%20and%20Quality%20Attributes.md)
4. [System Context and External Interfaces](./chapters/04-System%20Context%20and%20External%20Interfaces.md)

### Part II: Overall Architecture & Public Contracts
5. [Overall Architecture](./chapters/05-Overall%20Architecture.md)
6. [Logical Component Architecture](./chapters/06-Logical%20Component%20Architecture.md)
7. [Maven Modules](./chapters/07-Maven%20Modules.md)
8. [Package Layout](./chapters/08-Package%20Layout.md)
9. [Public API](./chapters/09-Public%20API.md)

### Part III: Core Data Structures & Intermediate Representations
10. [Semantic Model](./chapters/10-Semantic%20Model.md)
11. [FEEL AST](./chapters/11-FEEL%20AST.md)
12. [Runtime IR](./chapters/12-Runtime%20IR.md)

### Part IV: Compiler Pipeline & Execution Engines
13. [XML Frontend](./chapters/13-XML%20Frontend.md)
14. [FEEL Parser](./chapters/14-FEEL%20Parser.md)
15. [Semantic Analysis](./chapters/15-Semantic%20Analysis.md)
16. [Compiler Passes](./chapters/16-Compiler%20Passes.md)
17. [Internal Compiler Architecture](./chapters/17-Internal%20Compiler%20Architecture.md)
18. [Java Generator](./chapters/18-Java%20Generator.md)
19. [Future Generators](./chapters/19-Future%20Generators.md)

### Part V: Operational, Quality & Cross-Cutting Architecture
20. [Testing Strategy](./chapters/20-Testing%20Strategy.md)
21. [Performance](./chapters/21-Performance.md)
22. [Deployment and Operational Architecture](./chapters/22-Deployment%20and%20Operational%20Architecture.md)
23. [Security and Trust Boundaries](./chapters/23-Security%20and%20Trust%20Boundaries.md)
24. [Failure Model and Resilience](./chapters/24-Failure%20Model%20and%20Resilience.md)
25. [Data Lifecycle, Caching, and Compatibility](./chapters/25-Data%20Lifecycle%20Caching%20and%20Compatibility.md)
26. [Observability and Supportability](./chapters/26-Observability%20and%20Supportability.md)
27. [Build, Release, and Supply Chain](./chapters/27-Build%20Release%20and%20Supply%20Chain.md)

### Part VI: Governance, Risks & Evolution
28. [Architecture Traceability and Conformance](./chapters/28-Architecture%20Traceability%20and%20Conformance.md)
29. [Architecture Risks and Technical Debt](./chapters/29-Architecture%20Risks%20and%20Technical%20Debt.md)
30. [Roadmap](./chapters/30-Roadmap.md)

### Part VII: Appendices
31. [Reference Material & Appendices](./chapters/31-Appendices.md)

Reference: [Glossary](../glossary.md)
