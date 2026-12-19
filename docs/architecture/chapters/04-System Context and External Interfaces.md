# Chapter 4 — System Context and External Interfaces [IMPLEMENTATION-ALIGNED]

<!-- generated-toc:start -->
## Table of contents

- [4.1 Purpose and System Scope](#contents-section-1)
- [4.2 System Context Architecture](#contents-section-2)
- [4.3 External Interfaces and SPI Contracts](#contents-section-3)
- [4.4 Boundary Invariants and Architectural Isolation](#contents-section-4)
<!-- generated-toc:end -->

<a id="contents-section-1"></a>
## 4.1 Purpose and System Scope

This chapter defines the system context and external integration boundaries of the DMN Compiler Toolkit. It establishes clear architectural lines separating compiler-owned responsibilities (parsing, semantic validation, intermediate representation, optimization, and code generation) from external systems (source repositories, application hosts, deployment runtimes, and client protocols).

<a id="contents-section-2"></a>
## 4.2 System Context Architecture

The compiler toolkit operates as a deterministic transformation pipeline and high-performance runtime engine:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    subgraph Sources["DMN Sources & Providers"]
        XML["DMN 1.3/1.5/1.6 XML & .decision DSL"]
        REPO["Model Repositories / Git"]
        CLASSPATH["Classpath / Filesystem / In-Memory Resolvers"]
    end

    subgraph Toolkit["DMN Compiler Toolkit Pipeline"]
        RESOLVER["DmnModelResolver (dmn-compiler)"]
        FRONTEND["Frontends (VTD-XML & ANTLR4 DSL)"]
        FEEL["FEEL Parser (ANTLR4)"]
        SEMANTICS["Whole-Model Semantic Analysis"]
        IR["Runtime IR Lowering & Static Optimizer"]
        DMNIR["Portable DMNIR v1.0 (.dmnir + SHA-256)"]
        BACKENDS["Code Generators (Java, Spark SQL, Flink SQL, gRPC, Rust/Wasm)"]
        INTERPRETER["JVM Runtime Interpreter & Tracing (dmn-runtime)"]
    end

    subgraph ExecutionHosts["Target Execution & Authoring Hosts"]
        APP["Embedded JVM & GraalVM Native Apps"]
        DATA["Apache Spark 4.2 & Apache Flink 2.3"]
        EDGE["Native Rust / Arrow FFI / Browser & Edge Wasm"]
        GRPC_SRV["gRPC Microservices (dmn-grpc / native)"]
        IDE["VS Code (dmn-lsp) & AI Agents (12-tool MCP)"]
    end

    XML --> RESOLVER
    REPO --> RESOLVER
    CLASSPATH --> RESOLVER
    RESOLVER --> FRONTEND
    FRONTEND --> FEEL
    FEEL --> SEMANTICS
    SEMANTICS --> IR
    IR --> DMNIR
    IR --> BACKENDS
    IR --> INTERPRETER
    DMNIR --> EDGE
    BACKENDS --> APP
    BACKENDS --> DATA
    BACKENDS --> GRPC_SRV
    INTERPRETER --> APP
    INTERPRETER --> IDE
```

<a id="contents-section-3"></a>
## 4.3 External Interfaces and SPI Contracts

The toolkit exposes clearly defined, immutable interfaces to host applications:

| Interface / SPI | Module | Architectural Role & Contract |
| --- | --- | --- |
| `DmnModelResolver` | `dmn-compiler` | **Source Provider SPI**: Resolves import URIs, namespaces, and file locations into immutable `DmnSource` instances without leaking underlying filesystem details (`FilesystemDmnModelResolver`, `ClasspathDmnModelResolver`, `InMemoryDmnModelResolver`). |
| `DmnCompiler` | `dmn-compiler` | **Compiler Facade**: Main orchestration entry point. Accepts compilation options and model sources; emits `DmnCompilationResult` containing ordered diagnostics and `DmnCompiledModel`. |
| `DmnCompiledModel` | `dmn-compiler` | **Immutable Compiled Handle**: Thread-safe name-based & Protobuf evaluation handle (`evaluate`, `evaluateInputs`, `evaluateDecision`, `evaluateWithTrace`). |
| `DmnRuntime` | `dmn-runtime` | **Execution Engine**: Evaluates `RuntimeModel` (`evaluate` and `evaluateWithTrace`) with default-deny `ExternalJavaPolicy` and FEEL-aware equality (`DmnRuntime.equal`). |
| `DmnIrArtifactReader` | `dmn-ir-codec` | **Portable Artifact Codec**: Bounded wire decoding, fail-closed capability checks, and canonical-wire SHA-256 verification for `DMNIR v1.0` artifacts. |
| `DmnGrpcGenerator` | `dmn-grpc` | **Network Transport Adapter**: Exposes compiled decision models over generic and strongly-typed gRPC/Protobuf HTTP/2 protocols (plus `dmn-grpc-native` sidecar). |
| `DmnLspServerMain` / `DmnMcpServer` | `dmn-lsp` | **Authoring & Agentic Interface**: Pure-Java LSP 3.17 language server for VS Code and workspace-sandboxed 12-tool MCP server with DMN Workbench. |

<a id="contents-section-4"></a>
## 4.4 Boundary Invariants and Architectural Isolation

To maintain high performance and robust security, the toolkit enforces four strict architectural invariants:

1. **Zero Runtime XML Dependency (ADR-0008)**: The production runtime engine (`dmn-runtime`) and generated Java code have zero compile-time or runtime dependencies on XML parsers, VTD-XML, or DOM libraries.
2. **Zero Runtime Reflection (ADR-0013)**: Generated code and runtime evaluators invoke strongly typed getters, direct variable slots, and static dispatcher methods, avoiding `java.lang.reflect` and JVM dynamic proxy overhead.
3. **Hermetic Resolution (ADR-0017)**: The compiler does not perform uncontrolled ambient filesystem or network lookups. All model dependencies must be resolved through configured `DmnModelResolver` boundaries.
4. **Stateless Compiler Pipelines (ADR-0005 & ADR-0011)**: All intermediate representations (Semantic Model, FEEL AST, Runtime IR) are strictly immutable. Compilation runs produce zero shared mutable side-effects.

