# Business & IT Sponsors Guide

Last reviewed: 2026-12-20 (`v1.6.0`)

The **DMN Compiler Toolkit** turns regulated business rules (pricing, credit underwriting, payment routing, compliance gating, data quality) into **fast, auditable, portable decision artifacts** — authored once and executed identically across microservices, streaming pipelines, analytics lakehouses, and browsers.

---

## Why Organizations Adopt the Toolkit

| Business Outcome | How the Toolkit Delivers It | Proof Point |
| --- | --- | --- |
| **Eliminate "Rules Drift" Across Platforms** | Author once in OMG DMN XML or `.decision` DSL; compile once to a signed `DMNIR v1.0` artifact with a canonical SHA-256 digest and deploy everywhere without hand-translating rules into SQL, Java, or Rust. | **3,439 / 3,439 (`100.00%`)** pinned OMG DMN TCK compliance across all execution engines ([TCK Conformance](../tck-conformance.md)). |
| **Zero Financial Rounding Errors** | Exact arbitrary-precision decimal arithmetic (`BigDecimal` / `DECIMAL128`) end-to-end — including JSON, Protobuf, and Apache Avro (`logicalType: decimal`) streaming payloads. | Verified bit-for-bit against exact-value codec vectors and `0` fallback across Spark SQL and Flink SQL. |
| **Lower Cloud & Compute Spend** | Compiled code eliminates interpreter reflection, GC churn, and Python/JVM UDF serialization overhead — running existing workloads on a fraction of the cores. | **~185×–552×** faster than tested legacy JVM DMN interpreters; **zero-UDF** Spark/Flink SQL; **zero-JVM** Rust & WebAssembly ([Performance Gains](performance-and-benchmarks.md#performance-gains-at-a-glance)). |
| **Faster, Safer Policy Changes** | Business analysts and engineers co-author in Git + VS Code with instant test feedback, automated PR policy-impact diffs (`dmnc diff`), and zero-downtime hot-reloading. | Built-in `evaluateWithTrace`, counterfactual explanations, and `dmn.outcome/1` audit headers on every decision. |
| **Zero Vendor Lock-In** | Open OMG DMN `1.3` / `1.5` / `1.6` standard, round-trip DMN XML export, Apache-2.0 licensed, and portable across Java, Rust, WebAssembly, Spark, Flink, Kafka Streams, and gRPC. | Lossless `DMNIR -> DMN XML` round-trip verified across `10,317 / 10,317` executions. |

---

## Performance Gains at a Glance

Decision logic no longer needs to be a bottleneck or a separate remote service:

- **JVM Microservices & Kafka Streams:** Compiled Java rules execute up to **260×–550× faster** than tested legacy DMN interpreters (`13.7M ops/s` on small models, `209k ops/s` on full OMG Ch. 11 loan origination), and run **in-process** inside Kafka Streams `4.x` with zero network hops.
- **High-Frequency / Low-Latency Edge:** Standalone Rust compiles the same rules into zero-JVM native binaries (`69M ops/s` small, `1.38M ops/s` OMG Ch. 11) with zero GC pauses — deployable as native services, Arrow FFI libraries, or Linux Panama FFM shared libraries inside Kubernetes pods.
- **Analytics & Streaming Lakehouses:** Apache Spark SQL and Apache Flink SQL run **100% natively in SQL with zero UDFs** (`946k rows/s` small, `52k rows/s` OMG Ch. 11 on Spark 4.2.0), avoiding costly JVM/Python serialization overhead.

For the complete measured numbers, benchmark corpus, and technical explanation of how these gains are achieved, see [Performance & Benchmarks](performance-and-benchmarks.md).

---

## Recommended Next Steps by Stakeholder

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    Biz["Business & IT Sponsors"] --> Cap["Capability Maturity & TCK Evidence"]
    Biz --> Perf["Performance Gains & Benchmarks"]
    Biz --> Play["Live Browser WASM Playground"]
    Eng["Engineering Managers"] --> EmGuide["Engineering Manager Guide"]
    Arch["Enterprise Architects"] --> ArchGuide["Enterprise Architect Guide"]
    Dev["Delivery Teams"] --> Manual["User Manual & Developer Guides"]
```

- **Try it live in your browser (zero install):** [Live WebAssembly Playground](../playground.md)
- **Review standards & audit evidence:** [TCK Conformance Record](../tck-conformance.md) and [Capability Maturity](../capabilities.md)
- **Delivery & governance planning:** [Engineering Manager Guide](engineering-manager-guide.md) and [Enterprise Architect Guide](architect-guide.md)
