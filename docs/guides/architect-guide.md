# Enterprise Architect Guide

Last reviewed: 2026-12-22 (`v1.7.0`)

This guide provides technical decision-makers and enterprise system architects with an evaluation framework for embedding and operating the **DMN Compiler Toolkit** within mission-critical architectures.

---

## 1. Architectural Philosophy: Compilation vs. Interpretation

Traditional rule engines (e.g., Drools/KIE, Camunda/Fluxnova DMN) rely primarily on runtime interpretation: parsing XML models into runtime graphs, looking up variables in maps, and maintaining mutable execution contexts.

The **DMN Compiler Toolkit** adopts an ahead-of-time (AOT) compiler architecture built around a frozen portable intermediate representation (**`DMNIR v1.0`**, [ADR-0027](../architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)):

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    A["DMN 1.3/1.5/1.6 XML or .decision DSL"] --> B["Frontends (VTD-XML / ANTLR4)"]
    B --> C["Protobuf Semantic Model & FEEL AST"]
    C --> D["Semantic Analysis & Static Optimizer"]
    D --> E["Portable DMNIR v1.0 (.dmnir + SHA-256)"]
    D --> F["Immutable Runtime IR"]
    F --> G1["Java Interpreter (dmn-runtime)"]
    F --> G2["Generated Java (dmn-generator-java)"]
    F --> G3["Spark SQL CTEs (dmn-generator-sparksql)"]
    F --> G4["Flink SQL CTEs (dmn-generator-flinksql)"]
    F --> G5["Generic & Typed gRPC (dmn-grpc / native)"]
    E --> H1["Standalone Rust / Arrow FFI (dmn-generator-rust)"]
    E --> H2["WebAssembly (--target wasm)"]
    E --> H3["DMN 1.3/1.5/1.6 XML Export"]
```

### Key Architectural Advantages

1. **Single Source of Truth (`DMNIR v1.0`):** Models authored in DMN XML or `.decision` DSL compile once into a canonical, SHA-256-digested `.dmnir` artifact that targets JVM, native Rust, Apache Arrow FFI, WebAssembly, Spark SQL, Flink SQL, and gRPC without hand-rewriting rules per platform.
2. **Zero-Reflection Generated Hot Paths:** Generated Java classes (`dmn-generator-java`) use flat `int`-indexed slots, hoisted `static final` `RuntimeType` and `BigDecimal` pools, and direct method calls ([ADR-0013](../architecture/adr/adr-0013-no-reflection-in-generated-code.md), [ADR-0017](../architecture/adr/adr-0017-runtime-independence-and-minimal-dependency-boundary.md)). Model-defined external Java calls remain gated behind an explicit default-deny `ExternalJavaPolicy`.
3. **Immutable, Thread-Safe Execution:** Compiled models, Runtime IR, and generated Java/Rust/Wasm engines are immutable and lock-free. 16-thread isolation across backends and distinct `ExternalJavaPolicy` instances is verified by `DmnRuntimeAndBackendConcurrencyTest`.
4. **Deterministic, Exact Arithmetic:** All backends preserve exact IEEE-754 `DECIMAL128` semantics (`3,439 / 3,439` official OMG DMN TCK cases; see [TCK Conformance](../tck-conformance.md) and [Capability Maturity](../capabilities.md) for authoritative per-backend verification status).

---

## 2. Deployment Topologies

| Topology | Primary Module / Artifact | Target Runtime | Verified Characteristics & Trade-Offs |
| --- | --- | --- | --- |
| **1. Embedded JVM Library** | `dmn-generator-java` / `dmn-runtime` | JDK 25+ (Spring Boot, Quarkus, Kafka Streams, Flink) | In-process Java bytecode; `13.70M` Small / `3.44M` Medium / `209.5k` Big ops/s in forked JMH on measured 4-core host; zero native FFI friction. |
| **2. Standalone Native Rust / Arrow FFI** | `dmn-generator-rust` (`pub mod typed`, `pub mod arrow_ffi`) | Linux/macOS/Windows native binary, Python (PyArrow/Polars), DuckDB, Panama FFM | Zero JVM, zero external crates, zero GC pauses; `68.99M` Small / `263.2M` Medium batch / `1.21M–1.38M` Big ops/s (`495k` ops/s on 100k unique worst-case payloads); `757k` Big rows/s via Arrow FFI. |
| **3. Browser, Edge & Polyglot Wasm** | `dmn-generator-rust --target wasm` | Node.js, Browsers, Cloudflare Workers, Wasmtime | `~60 KB` zero-dependency `.wasm` binary + `dmn_wasm_host.mjs`; see [WebAssembly Usage Guide](webassembly-guide.md). |
| **4. Polyglot gRPC Service** | `dmn-grpc` | Container / Kubernetes / Service Mesh | Generic `Evaluate` and model-specific typed Protobuf/gRPC over Netty HTTP/2 (`3,439 / 3,439` TCK verified); network/IPC latency applies. |
| **5. Distributed Lakehouse & Streaming SQL** | `dmn-generator-sparksql`, `dmn-generator-flinksql` | Apache Spark `4.2.0` & Apache Flink `2.3.1` | 100% native pure-CTE SQL (`0` UDFs, `0` fallback across `3,439 / 3,439` TCK cases on both Spark and Flink); `946k` Small / `358k` Medium / `52k` Big Spark rows/s on measured host. |
| **6. Developer & Agentic Authoring** | `dmn-lsp`, `editors/vscode`, `dmnc` CLI | VS Code, CI/CD, AI coding agents (`--mcp`) | Live FEEL diagnostics, DRG previews, scenario witness synthesis (`synthesize`), and workspace-sandboxed read-only-by-default MCP server; see [LSP, VS Code & MCP Guide](lsp-and-vscode-guide.md). |

*Note: All throughput numbers above reflect the measured 4-physical-core host and 3-model benchmark corpus; see [Performance & Benchmarks](performance-and-benchmarks.md) for methodology, amortized cost vs. latency distinctions, and interface-overhead boundaries.*

---

## 3. Trust Boundaries & Security Architecture

The toolkit enforces strict boundaries between build-time compilation and untrusted runtime payloads (see `SECURITY.md` at repository root):

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    subgraph TrustedZone["Trusted Build / CI Pipeline"]
        SRC["DMN XML / .decision"] --> Comp["Compiler Toolkit & Analyzer"]
        Comp --> Artifact["Verified .dmnir / Java / SQL / Rust / Wasm"]
    end
    subgraph ExecutionZone["Production Runtime"]
        Artifact --> Engine["Runtime Engine"]
        Untrusted["Untrusted External Payload"] --> Engine
        Engine --> Output["Deterministic Decision Result"]
    end
```

- **Default-Deny External Java Policy (`ExternalJavaPolicy`):** Model-declared external Java functions are denied by default before class resolution; host applications must explicitly whitelist exact targets.
- **Bounded Parsing & Fuzzing:** XML, `.decision` DSL, FEEL, and `.dmnir` wire codecs enforce configurable size and depth limits and are continuously exercised by seeded grammar fuzzing (`FeelContinuousFuzzTest` / `feel-fuzz.yml`).
- **Workspace-Sandboxed MCP Server:** `dmn-lsp-*-server.jar --mcp --workspace <dir>` rejects path traversal (`SANDBOX_VIOLATION`) and defaults to strictly read-only tools unless `--allow-write` is explicitly enabled.

---

## 4. Standards Conformance, Performance & Governance

- **100.00% Self-Verified OMG DMN TCK Conformance:** Verified across **`3,439 / 3,439` pinned official CL2/CL3 test cases** on all **11 execution backends** (`37,829 / 37,829` outcomes; revision `83608b156ec261462f55d9826ea11bc44f3d9c7d`), locked by `tools/verify_tck_ratchet.py`, `-Ptck,tck-kafka`, `-Ptck,tck-kql`, `-Ptck,tck-duckdb`, and the release Flink TCK gate.
- **Transparent Benchmarks & Claim Discipline:** Full cross-provider results, optimization phases (`JAVA-OPT-01/02`, `RUST-OPT-01..03`, Pure-CTE Spark SQL), and methodology boundaries are maintained in the [Performance & Benchmarks Guide](performance-and-benchmarks.md).
- **Zero Silent Failures:** All parsing, semantic analysis, and lowering diagnostics are captured in first-class `DiagnosticSink` objects ([ADR-0012](../architecture/adr/adr-0012-diagnostics-as-first-class-objects.md)).
- **Architecture Decision Records:** Formal ADRs (`ADR-0001` through `ADR-0030`) document compiler topology, wire contracts, naming policies, and release capability gates; see the [ADR Index](../architecture/adr/generall-adr.md).
