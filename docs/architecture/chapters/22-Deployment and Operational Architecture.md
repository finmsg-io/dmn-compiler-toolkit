# Chapter 22 — Deployment and Operational Architecture [IMPLEMENTATION-ALIGNED]

<!-- generated-toc:start -->
## Table of contents

- [22.1 Purpose and Operational Overview](#contents-section-1)
- [22.2 Deployment Topologies and Operating Modes](#contents-section-2)
- [22.3 Deployment Architecture Pipeline](#contents-section-3)
- [22.4 Concurrency, Lifecycle, and Thread-Safety Invariants](#contents-section-4)
- [22.5 Resource Bounding and Operational Isolation](#contents-section-5)
<!-- generated-toc:end -->

<a id="contents-section-1"></a>
## 22.1 Purpose and Operational Overview

This chapter defines the deployment topologies, execution lifecycle, concurrency rules, and operational boundaries of the DMN Compiler Toolkit across enterprise production environments. The toolkit is engineered for zero-footprint embedding, high-throughput batch execution, and low-latency microservice serving.

<a id="contents-section-2"></a>
## 22.2 Deployment Topologies and Operating Modes

The toolkit supports six distinct operational deployment topologies:

| Deployment Mode | Build vs Runtime Characteristics | Target Use Case & Operational Profile |
| --- | --- | --- |
| **Ahead-of-Time (AOT) Java Generation** | DMN XML / `.decision` compiled during build into zero-reflection Java classes (`dmn-generator-java`). | Low-latency JVM services (risk engines, payment routing); sub-microsecond hot paths with zero XML/FEEL parsing at runtime. |
| **Embedded JVM Interpreter & Tracing** | Models compiled into immutable `DmnCompiledModel` instances (`dmn-compiler` / `dmn-runtime`), with optional `evaluateWithTrace`. | Dynamic decision platforms, hot-reloadable policies, explainability, and bounded policy replay (`DmnPolicyDiff`). |
| **Standalone Native Rust, Arrow FFI & WebAssembly** | Portable `DMNIR v1.0` compiled by `dmn-generator-rust` into zero-JVM, zero-crate Rust (`typed`, `arrow_ffi`) or standalone `wasm32` (`--target wasm`). | Native binaries, Python/Polars/DuckDB Arrow FFI, browsers, Cloudflare Workers, and Wasmtime edge runtimes. |
| **Distributed SQL (Apache Spark & Apache Flink)** | Pure-CTE SQL (`dmn-generator-sparksql`, `dmn-generator-flinksql`, 0 UDFs, 0 fallback across 3,439 TCK cases). | Lakehouse batch/streaming enrichment on Spark 4.2.0 and append-only streaming on Flink 2.3.1. |
| **gRPC Decision Microservice & Native Sidecar** | Generic and strongly-typed Protobuf/gRPC over Netty HTTP/2 (`dmn-grpc` and GraalVM `dmn-grpc-native`). | Polyglot enterprise microservices requiring centralized decision serving. |
| **Developer CLI, IDE & Agentic Tooling** | `dmnc` CLI (JVM & GraalVM Native), `dmn-lsp` VS Code extension (`.vsix`), and workspace-sandboxed 12-tool MCP server (`--mcp`) + DMN Workbench. | CI/CD validation, scenario synthesis, policy diffing, and interactive authoring. |

<a id="contents-section-3"></a>
## 22.3 Deployment Architecture Pipeline

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    subgraph BuildPhase["Build-Time & CI/CD Pipeline"]
        DMN["DMN 1.5 XML Files"]
        COMPILER["dmn-compiler / dmn-generator-java"]
        GEN_SRC["Deterministic Generated Java Classes"]
        JAR["Application JAR / Microservice Container"]

        DMN --> COMPILER
        COMPILER --> GEN_SRC
        GEN_SRC --> JAR
    end

    subgraph RuntimeTopology["Production Runtime Topologies"]
        subgraph ModeA["Mode 1: AOT Embedded Java"]
            EXEC_A["Direct Java Method Invocations<br/>(Sub-microsecond, Zero-Reflection)"]
        end

        subgraph ModeB["Mode 2: Embedded Interpreter"]
            EXEC_B["CompiledModel (In-Memory IR)<br/>(Evaluated via dmn-runtime)"]
        end

        subgraph ModeC["Mode 3: gRPC Microservice"]
            GRPC["gRPC Server (dmn-grpc)<br/>(Protobuf Dynamic Dispatch)"]
        end
        JAR --> EXEC_A
        JAR --> EXEC_B
        JAR --> GRPC
    end
    subgraph Clients["Consuming Clients"]
        APP_THREAD["Application Threads (Concurrent)"]
        REMOTE_CLIENT["Polyglot Clients (gRPC / REST)"]
    end
    APP_THREAD --> EXEC_A
    APP_THREAD --> EXEC_B
    REMOTE_CLIENT --> GRPC
```

<a id="contents-section-4"></a>
## 22.4 Concurrency, Lifecycle, and Thread-Safety Invariants

The operational runtime architecture strictly enforces immutability and thread safety:

- **Immutable `DmnCompiledModel`**: Once compiled, `DmnCompiledModel` and `RuntimeModel` instances are completely immutable and thread-safe. A single instance can be shared across concurrent worker threads without synchronization locks (verified by `DmnRuntimeAndBackendConcurrencyTest`).
- **Invocation-Scoped Evaluation State**: All evaluation state (input bindings, intermediate slot values, optional `TraceCollector`) is strictly scoped to the invoking thread or request. No state is persisted across requests.
- **Garbage Collection Optimization**: Slot-based evaluation and primitive boxing elimination minimize runtime object allocations, maintaining flat GC pause profiles even under heavy load.
- **Zero Background Threads**: The core compiler and runtime do not spawn daemon threads, thread pools, or static background workers. Resource management remains completely under host application control.

<a id="contents-section-5"></a>
## 22.5 Resource Bounding and Operational Isolation

To prevent resource exhaustion and noisy-neighbor interference in shared container environments:

1. **Stack Depth Bounding**: The FEEL evaluator and compiler AST walkers enforce configurable recursion limits to prevent `StackOverflowError` attacks from deeply nested expressions.
2. **Deterministic Memory Footprint**: Memory consumption during compilation scales linearly $O(N)$ with model size (number of decision rules and AST nodes) without quadratic blowout.
3. **Graceful Degradation**: Input resolution failures or invalid types result in structured error objects (`EvaluationResult.hasErrors()`) rather than JVM crashes or unhandled runtime exceptions.

