# Engineering Manager Guide

Last reviewed: 2026-12-20 (`v1.6.0`)

This guide helps **Engineering Managers and Tech Leads** evaluate delivery velocity, operational risk, team onboarding, and governance controls when adopting the **DMN Compiler Toolkit**.

---

## 1. Team Velocity & Developer Experience

The toolkit brings modern software engineering workflows to business decision management:

- **Git-native authoring:** Teams author rules in `.decision` DSL (or standard DMN `1.3`/`1.5`/`1.6` XML), review clean line-by-line diffs in pull requests, and enforce deterministic formatting with `dmnc format --check`.
- **IDE & AI-assisted workflows:** The [VS Code Extension](vscode-plugin-tutorial.md) provides live diagnostics, Test Explorer, interactive "Try This Decision" sandboxing, exact-decimal boundary stepping, and rule-coverage gutters. The bounded [MCP Server & DMN Workbench](mcp-server-tutorial.md) lets AI coding agents validate, test, and diff rules safely within workspace boundaries.
- **Automated PR impact reviews:** `dmnc diff v1.decision v2.decision --dataset replay.json --format pr-md` generates a Markdown PR review card showing exact output and rule-trace deltas before a policy change ships to production.

---

## 2. Operational Safety & Governance

| Risk Area | Built-In Safeguard |
| --- | --- |
| **Silent rule regressions** | Automated TCK regression ratchet (`3,439 / 3,439` cases), inline `test` blocks, and CI replay gates (`--fail-on-output-change`). |
| **Poison pills & stream outages** | Kafka Streams `dmn.outcome/1` contract routes malformed inputs (`MALFORMED_INPUT`) and domain errors (`EVALUATION_ERROR`) to DLQ topics without crashing stream threads, while preserving Kafka tombstones. |
| **Auditability & traceability** | Every `DMNIR v1.0` artifact carries a canonical `sha256:...` digest propagated in Kafka headers (`dmn.model.digest`, `dmn.model.version`), plus zero-overhead-when-disabled `evaluateWithTrace(...)`. |
| **Security & untrusted calls** | Default-deny `ExternalJavaPolicy` blocks arbitrary host reflection; embedded WebAssembly (`DmnWasmEvaluator`) isolates untrusted policy bundles in pure-Java linear memory. |
| **Zero-downtime policy rollouts** | `DmnReloadableEvaluator` swaps `DMNIR v1.0` or `.wasm` artifacts atomically mid-stream without restarting pods or dropping records ([ADR-0023](../architecture/adr/adr-0023-kafka-streams-pluggable-execution-runtimes.md)). |

---

## 3. Matching Execution Runtimes to Your Team

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Start["Choose Target Runtime"] --> JVM{"JVM Service?"}
    JVM -->|Microservice / Kafka Streams| GenJava["Generated Java\n(Default: fastest JVM, zero reflection)"]
    JVM -->|Dynamic Hot-Reload| Runtime["DmnRuntime + DmnReloadableEvaluator\n(No javac, atomic SHA-256 swap)"]
    JVM -->|Sandboxed Policy Bundles| Wasm["DmnWasmEvaluator (Chicory)\n(OS-independent, isolated memory)"]
    JVM -->|Heavy Models on Linux K8s| Ffm["DmnRustFfmEvaluator (JDK 25 FFM)\n(Zero-GC native .so)"]
    Start --> Data{"Data / Streaming Platform?"}
    Data -->|Lakehouse / Batch| Spark["Apache Spark SQL (0 UDFs)"]
    Data -->|Streaming SQL| Flink["Apache Flink SQL (0 UDFs)"]
    Start --> Edge{"Zero-JVM / Browser?"}
    Edge -->|Native Binary / Arrow| Rust["Standalone Rust Crate"]
    Edge -->|Browser / Edge| WasmEdge["WebAssembly (.wasm)"]
```

---

## 4. Direct Links for Your Delivery Team

- **Core User Guide:** [User Manual](user-manual.md) and [Authoring & Delivery Tutorial](decision-authoring-tutorial.md)
- **JVM & Streaming Guides:** [Java Developer Guide](developer-guide.md), [Apache Kafka Streams Guide](kafka-streams-developer-guide.md), [Apache Spark SQL Guide](spark-sql-developer-guide.md), [Apache Flink SQL Guide](flink-sql-developer-guide.md)
- **Systems & Edge Guides:** [Standalone Rust Guide](rust-generator-guide.md), [WebAssembly Guide](webassembly-guide.md)
- **Executive & Architecture Context:** [Business & IT Sponsors Guide](business-value-and-sponsors.md), [Performance & Benchmarks](performance-and-benchmarks.md), [Enterprise Architect Guide](architect-guide.md)
