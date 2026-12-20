# Performance & Cross-Provider Benchmarks (Java, Rust, Spark SQL, Flink SQL & Kafka Streams)

Last verified: 2026-12-20 (OpenJDK `25.0.2+10-LTS`, JMH `1.37`, Rust `--release --offline`, Spark `4.2.0`, Flink `2.3.1`, Kafka Streams `4.1.0`).

## Performance Gains at a Glance

Teams adopt the **DMN Compiler Toolkit** to eliminate decision-engine bottlenecks, cut compute costs, and run the exact same regulated rules everywhere without hand-translating them:

- **JVM Microservices — 185× to 552× faster than tested legacy JVM interpreters:** Compiled Java reaches **`13.70M ops/s`** (Small), **`3.44M ops/s`** (Medium), and **`209.5k ops/s`** on full OMG Ch. 11 loan origination — passing complex models where other JVM engines fail. → [How Generated Java achieves this](#1-why-generated-java-dmn-generator-java-is-a-major-jvm-asset)
- **Native Rust & Arrow FFI — 5× to 76× faster than compiled Java with zero GC pauses:** Standalone Rust reaches **`68.99M ops/s`** (Small), **`263.2M ops/s`** (Medium), and **`1.38M ops/s`** (Big OMG Ch. 11), plus **`31.07M rows/s`** zero-copy Arrow FFI for Python/Polars/DuckDB. → [How Standalone Rust achieves this](#2-standalone-rust-dmn-generator-rust-pub-mod-typed)
- **Lakehouse & Streaming — zero-UDF SQL, Microsoft KQL, and zero-hop Kafka Streams:** Apache Spark SQL processes up to **`946k rows/s`** with **`0` UDFs** (`100%` native Catalyst SQL), Apache Flink SQL `2.3.1` reaches **`200.5k rows/s`** (Small, **`2.40×` faster** in `v1.7.0`), **`191.0k rows/s`** (Medium), and **`23.6k rows/s`** (Big OMG Ch. 11, **`1.99×` faster**) with **`0` UDFs** and **`0` hash shuffles**, Apache Kafka Streams `4.x` reaches **`406,713 rec/s`** (`2.46 µs/rec`, `1` thread) with binary Protobuf (`DmnProtobufRecordCodec`) and **`6,401–9,446 rec/s`** end-to-end through `TopologyTestDriver` + Lossless JSON + `dmn.outcome/1` envelope framing, and Microsoft KQL compiles 32-rule binary range trees + vectorized `in (...)` probes in **`548.5 µs` (`1,823 compiles/s`)**. → [Complete Cross-Provider Shootout](#3-complete-cross-provider-shootout-single-threaded)

---

The **DMN Compiler Toolkit** demonstrates high single-core and columnar throughput across **Generated Java (`dmn-generator-java`)**, **Standalone Rust (`dmn-generator-rust`)**, **Pure-CTE Spark SQL (`dmn-generator-sparksql`)**, and **Apache Kafka Streams `4.x` (`dmn-integration-kafka-streams`)**, paired with **100.00% (`3,439 / 3,439`) official OMG DMN TCK conformance** on `optimized-generated-java`, `optimized-interpreter`, and `dmn-generator-rust`'s dynamic `evaluate(&BTreeMap)` API, plus differential parity gates on every benchmark tier.

> **Methodology & Scope Boundaries:**
> - **Tested scope:** Results cover **3 reference models** (`Traffic Violation`, `abigone`, `OMG Ch. 11 Loan Origination`) on one **4-physical-core (8 logical CPU) x86_64 host**. They support **"fastest among the tested configurations on this host and corpus"**, not a universal claim across all engines or workloads.
> - **Interface overhead:** Java slot inputs (`evaluateSlots`) and Rust `pub mod typed` batch slices avoid dynamic `Map` lookups and boxing that map-based engines perform; comparisons therefore measure both execution architecture and interface overhead.
> - **Amortized cost vs. latency:** All `µs/op` and `ns` values are **amortized per-evaluation loop/batch cost** (`1 / ops_per_sec`), **not** individual-request p99 tail latency, linear multi-socket scaling, or proportional cloud vCPU savings.
> - **TCK vs. typed-API parity:** The `3,439 / 3,439` official OMG DMN TCK pass covers the dynamic Rust `evaluate(&BTreeMap)` API. `pub mod typed` and `pub mod arrow_ffi` are separately verified by `1,000`-case and `10,000`-case exact parity gates against `evaluate(&BTreeMap)`.
> - **JMH measurement window:** Single-fork JMH runs support the large directional speedups better than exact fractional ratios.

---

## Executive Highlights

| Asset | Verified Proof Point (Measured Host & 3-Model Corpus) | Engineering Value |
| --- | --- | --- |
| **Generated Java (`dmn-generator-java`, `JAVA-OPT-02`)** | **Fastest tested JVM configuration (1 Thread, Forked JMH `1.37`):** Small **`13.70M ops/s`** (`0.073 µs` amortized), Medium **`3.44M ops/s`** (`0.291 µs` amortized), Big OMG Ch. 11 **`209.5k ops/s`** (`4.77 µs` amortized) | **~3.4×–5.2× faster** than our earlier Java baseline; **~10× Small / ~52× Medium** vs. tested jDMN AOT `10.2.0` and **~185×–552×** vs. tested Apache KIE `10.2.0`; **3,439 / 3,439 (100.00%)** OMG DMN TCK PASS; passes OMG Ch. 11 where tested jDMN and Fluxnova fail |
| **Standalone Rust (`dmn-generator-rust`, `RUST-OPT-03`)** | **Fastest tested configuration overall (1 Thread, batch/typed):** Small **`68.99M ops/s`** (`0.014 µs` amortized), Medium **`263.2M ops/s`** (`0.004 µs` amortized native / `144.9M` portable), Big OMG Ch. 11 **`1,384,766 ops/s`** (`0.722 µs` amortized) / **`1.21M ops/s`** full (`0.825 µs` amortized) | **~5.0× Small, ~76.6× Medium, ~6.6× Big** vs. post-`JAVA-OPT-02` JMH Java; survives 100k unique worst-case payloads at **`495k ops/s`** (`2.02 µs` amortized); **zero JVM**, **zero external crates**, dynamic API verified at **3,439 / 3,439** TCK PASS |
| **Zero-Copy Arrow FFI (`pub mod arrow_ffi`)** | **31.07M rows/s** (Small) and **756.8k rows/s** (Big OMG Ch. 11, 4 nested `Struct`s, 11 output cols) on 1 core | Zero-dependency Apache Arrow C Data Interface for **Python/PyArrow, Polars, DuckDB, Spark, and Java Panama FFM** with `10,000 / 10,000` exact parity |
| **Multi-Core Rust Scaling (4–8 Threads / 4 Physical Cores)** | **2.56M OMG Ch. 11 routing ops/sec**, **139.3M Small ops/sec**, **295.1M Medium ops/sec** | Stateless, lock-free, GC-free native execution scaling across the 4 measured physical cores (`2.37×–3.98×`) |
| **Pure-CTE Spark SQL (`dmn-generator-sparksql`)** | **946k rows/s** (Small), **358k rows/s** (Medium), **52k rows/s** (Big OMG Ch. 11) with **0 UDFs** | 100% native Catalyst Whole-Stage CodeGen SQL (`native=100%, fallback=0`), **600/600 exact parity**, zero JVM/Python UDF serialization tax |
| **Pure-CTE Apache Flink SQL (`dmn-generator-flinksql`, `SQL-OPT-01/02`)** | **200.5k rows/s** (Small, **`2.40×`** vs `v1.6.0`), **191.0k rows/s** (Medium), **23.6k rows/s** (Big OMG Ch. 11, **`1.99×`** vs `v1.6.0`) on `1M` rows (`P=4`, `0` UDFs, `0` hash shuffles) | Stateless per-row Flink `2.3.1` SQL (`3,439 / 3,439` native TCK PASS); shared CTE CSE + Janino stage splitting + compact `DECIMAL(18, s)` narrowing (`2.05×` speedup on `100k` rows vs wide `DECIMAL(38,10)`) |
| **Apache Kafka Streams `4.x` (`dmn-integration-kafka-streams`)** | **`406,713 rec/s`** (`2.46 µs/rec`) Binary Protobuf + Compiled Java / **`109,829 rec/s`** (`9.11 µs/rec`) Binary Protobuf + `DmnRuntime` (`1` thread); **`6,401–9,446 rec/s`** end-to-end `TopologyTestDriver` + Lossless JSON + `dmn.outcome/1` envelope & 5 UTF-8 headers | Zero-hop in-process evaluation (`63.5×` faster with binary Protobuf vs. `TopologyTestDriver` + JSON text framing, proving `>98%` of harness latency is mock-broker + JSON ser/de); **3,439 / 3,439 (100.00%)** TCK verified |
| **Microsoft KQL (`dmn-generator-kql`)** | **`548.5 µs/compile`** (`1,823 compiles/s`) for 32-rule balanced binary range-tree `iff(...)` + 8-way vectorized `in (...)` hash-set lowering; live `100k`-row Kustainer benchmark (`DmnKqlKustainerBenchmarkTest`) in Linux CI | Zero Azure SDK compile dependencies; **3,439 / 3,439 (100.00%)** native TCK lowering (`0` fallback) for ADX, Microsoft Fabric Eventhouse, and Microsoft Sentinel |

> **Downloadable Executive PDF Report:** [dmn-compiler-toolkit-performance-executive-report.pdf](../reports/dmn-compiler-toolkit-performance-executive-report.pdf)

---

## 1. Why Generated Java (`dmn-generator-java`) Is a Major JVM Asset

Enterprise JVM platforms (Spring Boot, Quarkus, Kafka Streams, Flink, high-throughput payment and underwriting microservices) need **zero-compromise DMN 1.5/1.6 compliance** inside the JVM without paying interpreter overhead:

- **Fastest among the tested JVM configurations across all 3 tiers** (measured under forked JMH `1.37`, zero JaCoCo, HotSpot C2 warmup, after `JAVA-OPT-01` + `JAVA-OPT-02`; `µs` values are amortized per-evaluation cost):
  - **Small (`Traffic Violation`):** **13,701,235 ops/s (0.073 µs amortized)** — ~**10.1×** faster than tested jDMN AOT `10.2.0`, ~**261×** faster than tested Apache KIE `10.2.0`, ~**26,298×** faster than tested FINOS Fluxnova `3.1.1`.
  - **Medium (`abigone.dmn`, 21 decisions):** **3,436,324 ops/s (0.291 µs amortized)** full DRG / **2,722,893 ops/s (0.367 µs amortized)** demand — ~**52.4×** faster than tested jDMN AOT `10.2.0`, ~**552×** faster than tested Apache KIE `10.2.0` (Fluxnova fails with `DMN-02003`).
  - **Big (`OMG Ch. 11 Loan Origination`, 11 decisions, 10 BKMs, nested structs, exact `DECIMAL128`):** **209,453 ops/s (4.774 µs amortized)** demand-driven / **199,100 ops/s (5.023 µs amortized)** full DRG — ~**185×** faster than tested Apache KIE `10.2.0`, while tested Goldman Sachs jDMN AOT, jDMN Interpreter, and FINOS Fluxnova fail or mismatch.
- **Toolkit Interpreter (`dmn-runtime`) also leads the tested interpreters:** `532.8k ops/s` (Small), `51.5k ops/s` (Medium), and `30.1k ops/s` (Big OMG Ch. 11 — ~**26.5×** faster than tested Apache KIE `10.2.0`), with **3,439 / 3,439 (100.00%)** OMG DMN TCK PASS.
- **Architectural edge (`JAVA-OPT-01` + `JAVA-OPT-02`):** Compiles DMN XML / `.decision` DSL once into flat `int`-indexed slot IR, hoists all `RuntimeType` and `BigDecimal` literals into `static final` constants, emits demand-driven `evaluateDecision` sub-DAG entrypoints and zero-allocation `COLLECT SUM/COUNT/MIN/MAX` decision tables, elides `checkFieldConstraints` for unconstrained types, and inlines unboxed `BigDecimal`/`String` arithmetic & comparisons.

---

## 2. Standalone Rust (`dmn-generator-rust` `pub mod typed`)

For ultra-low-latency trading, payment screening, fraud scoring, edge/sidecar microservices, WebAssembly, and deployments where JVM startup, memory footprint, or GC pauses are undesirable:

- **~5.0× to ~76.6× higher single-core throughput than post-`JAVA-OPT-02` forked JMH Generated Java on the measured batch/typed corpus:**
  - **Small (`Traffic Violation`):** **68,986,546 ops/s (0.014 µs amortized batch cost)** — ~**5.0×** vs. post-`JAVA-OPT-02` JMH Java, ~**1,315×** vs. tested Apache KIE `10.2.0`.
  - **Medium (`abigone.dmn`, 21-decision Boolean graph):** **263,224,394 ops/s (0.004 µs amortized batch cost)** with `-C target-cpu=native` (**144.86M ops/s** portable) — ~**76.6×** vs. post-`JAVA-OPT-02` JMH Java. Note that `4 ns/row` reflects vectorized batch amortization on a compact Boolean graph, not individual request latency.
  - **Big (`OMG Ch. 11 Loan Origination`, 11 decisions, 10 BKMs):** **1,384,766 ops/s (0.722 µs amortized)** demand-driven (`typed::evaluate_routing_batch`, ~**6.6×** vs. post-`JAVA-OPT-02` JMH Java) and **1,211,640 ops/s (0.825 µs amortized)** full 11-decision model (`typed::evaluate_batch`). On 100,000 unique, never-repeated worst-case payloads, throughput remains **495,385 ops/s (2.019 µs amortized)**.
- **Zero-allocation, zero-dependency architecture (`RUST-OPT-02` + `RUST-OPT-03`):**
  - Emits native `Copy` Rust structs (`Rec0..RecN`, `Inputs`, `Outputs`), binary `Dec { m: i128, s: i32 }` registers, Möller-Granlund 2-by-1 preinverted integer division (zero `__udivti3`), 2-iteration 17-digit `DECIMAL128` division, static `i64` decision-table specialization, zero-bounds-check `evaluate_batch` slices, and zero-copy **`pub mod arrow_ffi`**.
  - Generated crates have **empty `[dependencies]`** (zero third-party Cargo crates), **zero JVM**, and retain the full dynamic `evaluate(&BTreeMap)` API verified at **3,439 / 3,439 (100.00%)** on the official OMG DMN TCK (with `1,000`-case exact parity checks between `pub mod typed` and `evaluate(&BTreeMap)` per tier).

---

## 3. Complete Cross-Provider Shootout (Single-Threaded)

| Tier | Engine | Category | Parity Gate | Throughput | Amortized Cost (µs/op) | vs. JMH Java (`JAVA-OPT-02`) | vs. Apache KIE `10.2.0` |
| --- | --- | --- | --- | ---: | ---: | ---: | ---: |
| **Small** | **`toolkit-generated-rust` (`RUST-OPT-03` batch)** | COMPILER (Native) | PASSED (`1,000` + TCK `3,439`) | **68,986,546 ops/s** | **0.014** | **5.04×** | **1,314.5×** |
| Small | `toolkit-generated-rust` (`pub mod arrow_ffi`) | COMPILER (Native FFI) | PASSED (`10,000` + TCK `3,439`) | 31,066,369 rows/s | 0.032 | 2.27× | 592.0× |
| **Small** | **`toolkit-generated-java` (`JAVA-OPT-02` slots/demand, JMH)** | COMPILER (JVM) | PASSED (`200/200` + TCK `3,439`) | **13,701,235 ops/s** | **0.073** | **1.00×** | **261.1×** |
| Small | `goldmansachs-jdmn-aot-10.2.0` (JMH) | COMPILER (JVM) | PASSED (`200/200`) | 1,351,425 ops/s | 0.740 | 0.10× | 25.8× |
| Small | `spark-sql-4.2.0-pure-cte` (1M batch, 0 UDFs) | COMPILER (Spark) | PASSED (`200/200`) | 946,288 rows/s | 1.057 | 0.07× | 18.0× |
| Small | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (`200/200` + TCK `3,439`) | 532,792 ops/s | 1.877 | 0.04× | 10.2× |
| Small | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 52,481 ops/s | 19.054 | <0.01× | 1.0× |
| Small | `goldmansachs-jdmn-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 2,861 ops/s | 349.580 | <0.01× | 0.05× |
| Small | `finos-fluxnova-3.1.1` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 521 ops/s | 1,918.780 | <0.01× | 0.01× |
| **Medium** | **`toolkit-generated-rust` (`RUST-OPT-03` native batch)** | COMPILER (Native) | PASSED (`1,000` + TCK `3,439`) | **263,224,394 ops/s** | **0.004** | **76.60×** | **42,251.1×** |
| Medium | `toolkit-generated-rust` (`pub mod typed` portable) | COMPILER (Native) | PASSED (`1,000` + TCK `3,439`) | 144,858,676 ops/s | 0.007 | 42.16× | 23,251.8× |
| **Medium** | **`toolkit-generated-java` (`JAVA-OPT-02` full slots, JMH)** | COMPILER (JVM) | PASSED (`200/200` + TCK `3,439`) | **3,436,324 ops/s** | **0.291** | **1.00×** | **551.6×** |
| Medium | `toolkit-generated-java` (`JAVA-OPT-02` demand, JMH) | COMPILER (JVM) | PASSED (`200/200` + TCK `3,439`) | 2,722,893 ops/s | 0.367 | 0.79× | 437.1× |
| Medium | `spark-sql-4.2.0-pure-cte` (1M batch, 0 UDFs) | COMPILER (Spark) | PASSED (`200/200`) | 358,437 rows/s | 2.790 | 0.10× | 57.5× |
| Medium | `goldmansachs-jdmn-aot-10.2.0` (JMH) | COMPILER (JVM) | PASSED (`200/200`) | 65,624 ops/s | 15.238 | 0.02× | 10.5× |
| Medium | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (`200/200` + TCK `3,439`) | 51,547 ops/s | 19.400 | 0.02× | 8.3× |
| Medium | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 6,230 ops/s | 160.520 | <0.01× | 1.0× |
| Medium | `goldmansachs-jdmn-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 1,305 ops/s | 766.370 | <0.01× | 0.2× |
| Medium | `finos-fluxnova-3.1.1` | INTERPRETER (JVM) | `UNSUPPORTED` (`DMN-02003`) | — | — | — | — |
| **Big (Ch. 11)** | **`toolkit-generated-rust` (`typed::evaluate_routing_batch`)** | COMPILER (Native) | PASSED (`1,000` + TCK `3,439`) | **1,384,766 ops/s** | **0.722** | **6.61×** | **1,222.2×** |
| **Big (Ch. 11)** | **`toolkit-generated-rust` (`typed::evaluate_batch` full)** | COMPILER (Native) | PASSED (`1,000` + TCK `3,439`) | **1,211,640 ops/s** | **0.825** | **5.78×** | **1,069.4×** |
| Big (Ch. 11) | `toolkit-generated-rust` (`pub mod arrow_ffi`, 11 cols) | COMPILER (Native FFI) | PASSED (`10,000` + TCK `3,439`) | 756,788 rows/s | 1.321 | 3.61× | 668.0× |
| **Big (Ch. 11)** | **`toolkit-generated-java` (`JAVA-OPT-02` demand, JMH)** | COMPILER (JVM) | PASSED (`200/200` + TCK `3,439`) | **209,453 ops/s** | **4.774** | **1.00×** | **184.9×** |
| Big (Ch. 11) | `toolkit-generated-java` (`JAVA-OPT-02` full slots, JMH) | COMPILER (JVM) | PASSED (`200/200` + TCK `3,439`) | 199,100 ops/s | 5.023 | 0.95× | 175.7× |
| Big (Ch. 11) | `spark-sql-4.2.0-pure-cte` (100k batch, 0 UDFs) | COMPILER (Spark) | PASSED (`200/200`) | 52,121 rows/s | 19.186 | 0.33× | 46.0× |
| Big (Ch. 11) | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (`200/200` + TCK `3,439`) | 30,068 ops/s | 33.258 | 0.19× | 26.5× |
| Big (Ch. 11) | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 1,133 ops/s | 882.230 | 0.01× | 1.0× |
| Big (Ch. 11) | `goldmansachs-jdmn-aot-10.2.0` | COMPILER (JVM) | `UNSUPPORTED` (BKM) | — | — | — | — |
| Big (Ch. 11) | `goldmansachs-jdmn-10.2.0` | INTERPRETER (JVM) | `MISMATCH` (`null`) | — | — | — | — |
| Big (Ch. 11) | `finos-fluxnova-3.1.1` | INTERPRETER (JVM) | `UNSUPPORTED` (`DMN-02004`) | — | — | — | — |

---

## 4. Multi-Core Scaling, Anti-Bias Proof & Zero-Copy Arrow FFI

### Multi-Core Scaling (Standalone Rust `pub mod typed`)

Measured on an **8 logical-CPU (4 physical cores × 2 SMT)** Windows x86_64 host with synchronized `std::sync::Barrier` across `1 / 2 / 4 / 8` threads:

| Tier | Entrypoint | 1 Thread | 2 Threads | 4 Threads | **8 Threads** | **Scaling (1 → 8T)** |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| **Small (`Traffic Violation`)** | `typed::evaluate` | 34,982,624 ops/s | 73,346,477 ops/s | 110,690,671 ops/s | **139,251,087 ops/s** | **3.98×** |
| **Medium (`abigone`, 21 dec)** | `typed::evaluate` | 105,449,415 ops/s | 217,846,177 ops/s | 290,430,040 ops/s | **295,091,340 ops/s** | **2.80×** |
| **Big (`OMG Ch. 11`, full)** | `typed::evaluate` | 836,466 ops/s | 1,593,868 ops/s | 1,977,894 ops/s | **2,491,050 ops/s** | **2.98×** |
| **Big (`OMG Ch. 11`, routing)** | `typed::evaluate_routing` | 1,078,015 ops/s | 1,480,310 ops/s | **2,555,936 ops/s** | 2,523,221 ops/s | **2.37×** |

### Anti-Bias Verification: 100,000 Unique Worst-Case Random Payloads (`big-ch11-loan-origination`)

To rule out L2-cache residency, branch-predictor warming, or terminating-rate effects (`0.045 / 12 = 0.00375`, `Term = 36` in the shared cross-provider pool), Standalone Rust was also measured on a **single pass over 100,000 completely unique, never-repeated random payloads** (random repeating `Rate / 12` across `2.50%–9.99%`, random `Term` across `12–360` months, and all enum fields randomized):

| Workload (100,000 UNIQUE Random Payloads, Zero Reuse, 1 Thread) | Throughput | Mean Latency | Notes |
| --- | ---: | ---: | --- |
| **Small (`Traffic Violation`)** — random limits `20–130`, speeds `10–200` | **49,741,345 ops/s** | **0.020 µs** | Single pass, zero reuse (vs `69.0M` shared pool) |
| **Medium (`abigone`, 21 dec)** — random 10-bit boolean vectors | **92,644,062 ops/s** | **0.011 µs** | Single pass, zero reuse (vs `144.9M` portable pool) |
| **Big (`OMG Ch. 11`)** — random `Rate=2.50%–9.99%`, `Term=12–360m`, all enums random | **495,385 (full) / 491,995 (routing) ops/s** | **2.019 / 2.033 µs** | Zero payload reuse, spills L2 cache, 34-digit repeating `Rate/12`, ~2× more `pow` steps |

### Zero-Copy Apache Arrow C Data Interface FFI (`pub mod arrow_ffi`, 0 External Crates)

Generated Rust crates emit a zero-dependency **`pub mod arrow_ffi`** implementing the official Apache Arrow C Data Interface (`ArrowSchema` + `ArrowArray` with spec-compliant `release` callbacks). Callers from **Python (PyArrow), Polars, DuckDB, Spark, or Java Panama FFM** pass columnar Arrow buffers directly into Rust without JSON/Protobuf serialization or row-by-row marshaling:

| Tier (`10,000`-row Arrow `Struct` batch, 1 Thread) | Parity Gate | Throughput | Latency | vs. JMH Java (`JAVA-OPT-02`) | vs. Spark SQL |
| --- | --- | ---: | ---: | ---: | ---: |
| **Small (`Traffic Violation`)** | `10,000 / 10,000` PASSED | **31,066,369 rows/s** | **0.032 µs/row** | **2.27×** | **32.8×** |
| **Medium (`abigone`, 10 bool in → 21 bool out)** | `10,000 / 10,000` PASSED | **8,482,016 rows/s** | **0.118 µs/row** | **2.47×** | **23.7×** |
| **Big (`OMG Ch. 11`, 4 nested `Struct`s, 11 output cols)** | `10,000 / 10,000` PASSED | **756,788 rows/s** | **1.321 µs/row** | **3.61×** | **14.5×** |

---

## 5. Optimization & Tuning Architecture (Guide for Architects & Engineering Managers)

Every optimization across Java, Rust, and Spark SQL was engineered under three non-negotiable governance rules:
1. **Zero semantic shortcuts:** All **3,439 / 3,439 (100.00%)** official OMG DMN TCK cases must pass on `optimized-generated-java`, `optimized-interpreter`, and `dmn-generator-rust` with exact 34-digit IEEE-754 `DECIMAL128` arithmetic.
2. **Zero external runtime dependencies** in generated Rust crates (`[dependencies]` stays empty) and zero reflection in generated Java hot paths.
3. **Single source of truth:** Every backend compiles from the exact same `.dmnir` Intermediate Representation — no hand-rewritten rules per target language.

### Complete Catalog of Taken Optimizations & Measured Impact

| Target & Phase | Bottleneck Eliminated (Plain Language) | Engineering Technique | Verified Impact (1 Core) |
| --- | --- | --- | --- |
| **Compiler Frontend & IR (`dmn-compiler`, `dmn-optimizer`)** | Traditional DMN engines (KIE, Fluxnova, jDMN Interpreter) re-walk XML/AST trees, parse strings, and look up variables in hash maps on every request. | Compile DMN XML / `.decision` DSL **once** into flat `int`-indexed slot IR (`DMNIR`), fold constants and prune dead rules statically (`dmn-optimizer`), and emit direct target code. | Baseline Java already **54×–105×** faster than Apache KIE `10.2.0` (`3.06M` S / `656k` M / `61.6k` Big). |
| **Java Optimization (`JAVA-OPT-01`: `dmn-generator-java` & `dmn-runtime`)** | Generated Java was still allocating 30+ `RuntimeType` / `RuntimeField` / `List.of` metadata objects per request, evaluating unused DRG branches on every call, constructing diagnostic `String` paths on valid inputs, and doing double `HashMap` lookups (`containsKey` + `get`) during coercion. | **(1)** Hoisted all `RuntimeType` descriptors to `private static final` constants (`internType`), **(2)** emitted demand-driven `evaluateDecision(int resultSlot, Object[] inputSlots)` evaluating only the transitive dependency closure, **(3)** added inline scalar fast paths (`BigDecimal`/`String`/`Boolean`) in generated `coerce`/`equal`, and **(4)** made `DmnRuntime.checkFieldConstraints` path-building lazy + single-lookup `map.get` in `DmnRuntime.coerce`. | **1.75×–3.51× faster Java:** Small **`5.36M ops/s`** (`0.187 µs`), Medium **`2.30M ops/s`** (`0.434 µs`), Big OMG Ch. 11 **`160.3k ops/s`** (`6.24 µs`, **141.5×** vs KIE). **3,439/3,439** TCK PASS on both Java engines. |
| **Java Phase 2 (`JAVA-OPT-02`: `dmn-generator-java` & `dmn-runtime`)** | Generated Java was still parsing & heap-allocating `new BigDecimal("...")` on every rule/expression, allocating `ArrayList`s for `COLLECT SUM/COUNT/MIN/MAX` tables, running `checkFieldConstraints` on unconstrained types, and boxing `Integer` on every numeric comparison. | **(1)** Hoisted all `BigDecimal` literals into `private static final DEC_N` constants, **(2)** emitted zero-allocation scalar accumulators for `COLLECT SUM/COUNT/MIN/MAX` tables, **(3)** elided `DmnRuntime.bind`/`checkFieldConstraints` whenever `hasAnyFieldConstraint(type) == false`, **(4)** inlined unboxed `BigDecimal`/`String` arithmetic & comparisons + pre-sized `LinkedHashMap`. | **3.4×–5.2× faster than baseline Java:** Small **`13.70M ops/s`** (`73 ns`, `261×` vs KIE), Medium **`3.44M ops/s`** (`291 ns`, `552×` vs KIE), Big OMG Ch. 11 **`209.5k ops/s`** (`4.77 µs`, `185×` vs KIE). **3,439/3,439** TCK PASS on both Java engines. |
| **Rust Phase 1 — Zero-Alloc Generic Runtime (`RUST-OPT-01`)** | Early Rust (`1.3.0`) allocated heap `String`s for every decimal & text value and built `BTreeMap`s + `Vec` buffers per call, making it slower than warm HotSpot JIT. | Replaced heap `String`s with a 22-byte stack-inline `Coeff` (`Number` & `Text`), added borrow-only `bind_cow`/`field_borrow`, eliminated dead context maps, and added flat-slice `evaluate_into`. | Rust overtook pre-`JAVA-OPT-01` JMH Java on all 3 tiers (**5.5×** speedup on Big: `11.3k → 62.9k ops/s`). |
| **Rust Phase 2 — Zero-Allocation Typed API (`RUST-OPT-02`)** | Dynamic `Value` enums and `BTreeMap` record lookups forced every field read to search string keys and re-parse ASCII numbers into binary limbs. | Generated **`pub mod typed`** with native `Copy` Rust structs (`Inputs`, `Outputs`, nested `Rec0..RecN`), binary `Dec { m: i128, s: i32 }` registers, demand-driven `evaluate_<decision>`, and stack-only `COLLECT SUM` accumulators — while keeping `evaluate(&BTreeMap)` intact for TCK/dynamic callers. | **10×–221×** faster than pre-`JAVA-OPT-01` Java (`39.9M` S / `144.9M` M / `621k` Big). |
| **Rust Phase 3a — Hardware Integer Division (`RUST-OPT-03` Lever #1)** | Profiling showed **92% of Big OMG Ch. 11 runtime** was spent inside software 128-bit division (`__udivti3`) during financial `PMT` exponentiation & division. | Replaced `__udivti3` with **Möller-Granlund 2-by-1 preinverted integer division** (3 hardware multiplies per step), **2-iteration 17-digit chunking** (all 34 `DECIMAL128` digits in 2 steps), branchless `leading_zeros` digit counting, and 2-step 256-bit trimming. | Big OMG Ch. 11 crossed **sub-microsecond on 1 core** (`621k → 1.24M ops/s`, `0.81 µs`). |
| **Rust Phase 3b — Static `i64` Fast Paths (`RUST-OPT-03` Lever #2)** | Integer/fixed-scale business rules (`Age`, `CreditScore`, `Violation Points`) were paying 128-bit scale-alignment overhead on every comparison and addition. | Added zero-multiply same-scale `dec_add_opt`/`dec_sub_opt` fast paths and static `i64` decision-table specialization (falling back automatically to exact `DECIMAL128` for fractional or huge numbers). | Small jumped **`39.9M → 69.0M ops/s` (`14 ns`)**; full 11-decision Big crossed sub-µs (`1.21M ops/s`). |
| **Rust Phase 3c — Batch Slices, Thin LTO & Arrow FFI (`RUST-OPT-03` Levers #3, #3b & #4)** | Row-by-row FFI calls and cross-language serialization (JSON/Protobuf) bottleneck high-volume scoring pipelines in Python, Spark, and DuckDB. | Generated zero-bounds-check `evaluate_batch` slices (enabling AVX2 auto-vectorization), `[profile.release] lto="thin", codegen-units=1`, and zero-copy **`pub mod arrow_ffi`** (Apache Arrow C Data Interface, 0 external crates). | Medium hit **`263.2M ops/s` (`4 ns`)**; Big hit **`1.38M ops/s` (`722 ns`)**; Arrow FFI hit **`757k rows/s` Big / `31.1M rows/s` Small**. |
| **Distributed Pure-CTE Spark SQL (`dmn-generator-sparksql`)** | Running DMN inside Spark via Python/Scala UDFs serializes every row out of Spark's Tungsten memory into JVM/Python objects, destroying cluster throughput. | Compiles DMN directly into 100% native Spark SQL Common Table Expressions (`0` UDFs, `0` fallback), executed inside Spark Catalyst Whole-Stage CodeGen. | **`946k` S / `358k` M / `52k` Big rows/s** with `600/600` exact parity. |

### Architect & Engineering Manager Deployment Matrix

| Target Runtime | When to Choose It | Operational Characteristics | Governance & Verification Profile |
| --- | --- | --- | --- |
| **Generated Java (`dmn-generator-java`)** | Existing JVM microservices (Spring Boot, Quarkus, Kafka Streams, Flink) needing **13.70M S / 209k Big ops/s** with zero native FFI friction. | Drop-in JAR with zero reflection in generated hot paths; ~3.4×–5.2× faster than our earlier Java baseline. | **3,439 / 3,439 (100%)** OMG DMN TCK PASS (`optimized-generated-java` & `optimized-interpreter`). |
| **Standalone Rust (`dmn-generator-rust`)** | Ultra-low-latency trading, payment screening, fraud scoring, edge/WASM, or GC-free sidecars needing sub-microsecond amortized complex evaluation (`0.722–0.825 µs` Big on measured corpus). | Small native binary (or `~60 KB` `.wasm` module via `--target wasm`), zero JVM warmup, zero GC pauses. | Dynamic API **3,439 / 3,439 (100%)** OMG DMN TCK PASS; `pub mod typed` `1,000`-case parity per tier; **0 external crates**; verified on 100k unique worst-case payloads (`495k ops/s`, `2.02 µs` amortized). |
| **Rust Arrow FFI (`pub mod arrow_ffi`)** | Python (PyArrow/Polars), DuckDB, or Java Panama FFM batch scoring pipelines replacing slow Python/JVM UDFs. | **757k Big / 31.1M Small rows/s** on 1 core with **zero serialization overhead**. | Spec-compliant Apache Arrow C Data Interface (`release` callbacks verified, `10,000 / 10,000` parity). |
| **Pure-CTE Spark SQL (`dmn-generator-sparksql`)** | Petabyte-scale Lakehouse ETL (Delta Lake, Iceberg, Parquet) governed purely in SQL without deploying native binaries to executors. | 100% Catalyst Whole-Stage CodeGen (`0` UDFs, `0` Python/JVM ser-de); parameterized `local[N]` + partition sweep + plan/exec split (`SparkSqlPureCteBatchThroughputTest`). | Exact parity (`600/600`) with Java & Rust across all 3 tiers; `3,439 / 3,439` native TCK PASS. |
| **Pure-CTE Apache Flink SQL (`dmn-generator-flinksql`)** | Bounded batch and append-only streaming message enrichment (Kafka/Flink SQL) with `0` UDFs and exact `DECIMAL(38, 10)` semantics. | Built-in `datagen` → `blackhole` 3-tier benchmark (`FlinkSqlPureCteBatchThroughputTest`) with parallelism sweep, Calcite planning vs. execution split, and hash-exchange plan inspection. | **`3,439 / 3,439` (`100.00%`)** native OMG DMN TCK PASS (`0` fallback); verified exact row-count parity across all 3 tiers. |

### Hardened Pure-CTE Spark SQL 4.2.0 Assessment & Plan/Partition Sweep (`R15-13`)

Following the independent benchmark review, `SparkSqlPureCteBatchThroughputTest` was hardened to replace `local[*]` and fixed 8-partition cyclic inputs with explicit parameterized `local[N]` + input-partition sweeps (`-Dspark.bench.cores`, `-Dspark.bench.partitions`), per-iteration median/min/max reporting, separate Catalyst planning vs. execution timing, automatic zero-`Exchange` physical-plan assertions (`-Dspark.bench.explain=true` for `formatted`/`codegen`), fail-fast missing-model checks, diverse hash-seeded inputs, and exact row-count parity.

Measured baseline on `local[4]` (`10,000` rows, `warmup=1`, `iters=3`, `0` UDFs, `54/54` native queries, `0` fallback, `0` `Exchange` shuffles):

| Workload (`local[4]`, `10,000` rows) | Partitions (`P`) | Median Plan | Median Exec | Total Min..Max | Exec Throughput | Exec Cost |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| **Small (`Traffic Violation`, 2 dec)** | `1` / `4` / `8` | `260` / `148` / `158 ms` | `241` / `209` / `211 ms` | `291..512 ms` | `41k` / `48k` / `47k rows/s` | `24.1` / `20.9` / `21.1 µs/row` |
| **Medium (`abigone`, 21 dec DRG)** | `1` / `4` / `8` | `1,288` / `651` / `715 ms` | `863` / `515` / `460 ms` | `959..2,240 ms` | `12k` / `19k` / `22k rows/s` | `86.3` / `51.5` / `46.0 µs/row` |
| **Big (`OMG Ch. 11`, 11 dec, 10 BKMs)** | `1` / `4` / `8` | `447` / `427` / `392 ms` | `808` / `646` / `637 ms` | `960..1,438 ms` | `12k` / `15k` / `16k rows/s` | `80.8` / `64.6` / `63.7 µs/row` |

*Key findings:* (1) Physical plans contain **0 unexpected `Exchange` shuffles** across all three tiers; (2) on small `10k`-row batches, Catalyst planning (`148–1,288 ms`) accounts for ~40–60% of wall time, whereas at `1M` rows (`-Dspark.bench.full=true`) planning is amortized (`946k` S / `358k` M / `52k` Big rows/s); (3) all Spark numbers represent **cached batch amortized cost**, not single-request latency or distributed cluster scaling.

### Pure-CTE Apache Flink 2.3.1 SQL Benchmark & `v1.7.0` Tuning Gains (`FlinkSqlPureCteBatchThroughputTest`)

Measured on a **persistent shared `MiniCluster`** (`execution.target=remote`, `pipeline.object-reuse=true`, unthrottled `datagen` `'rows-per-second'='100000000'` → `blackhole` sink, `0` UDFs, `P=4`, `warmup=1`, `iters=3`, exact row-count parity verified on every tier):

| Workload (`P=4`, Flink `2.3.1` BATCH, Persistent `MiniCluster`) | HashEx | Rows | `v1.6.0` Baseline | `v1.7.0` (`SQL-OPT-01/02`) | Speedup | Per-Record Cost (`v1.7.0`) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| **Small (`Traffic Violation`, `DECIMAL(38,10)`)** | `0` | `100,000` | `25,170 rows/s` | `26,747 rows/s` | `1.06×` | `37.39 µs/row` |
| **Small (`Traffic Violation`, compact `DECIMAL(18,2)`)** | `0` | `100,000` | `25,170 rows/s` | **`54,755 rows/s`** | **`2.18×`** (`2.05×` vs wide) | **`18.26 µs/row`** |
| **Small (`Traffic Violation`, `1M` rows)** | `0` | `1,000,000` | `83,576 rows/s` | **`200,455 rows/s`** | **`2.40×`** | **`4.99 µs/row`** |
| **Medium (`abigone`, 21 dec DRG)** | `0` | `100,000` | `44,006 rows/s` | **`55,533 rows/s`** | **`1.26×`** | **`18.01 µs/row`** |
| **Medium (`abigone`, 21 dec DRG)** | `0` | `1,000,000` | `185,033 rows/s` | **`191,020 rows/s`** | **`1.03×`** | **`5.24 µs/row`** |
| **Big (`OMG Ch. 11`, 11 dec, 10 BKMs)** | `0` | `100,000` | `5,391 rows/s` | **`9,192 rows/s`** | **`1.71×`** | **`108.79 µs/row`** |
| **Big (`OMG Ch. 11`, 11 dec, 10 BKMs)** | `0` | `1,000,000` | `11,870 rows/s` | **`23,562 rows/s`** | **`1.99×`** | **`42.44 µs/row`** |

*Methodology notes:* `Median Exec` is the full-batch execution time for all `100,000` or `1,000,000` rows; `Per-Record Cost` is the amortized cost per row (`Median Exec / Rows`). At `1,000,000` rows on `P=4`, Small and Medium both saturate the built-in `datagen` sequence-source ceiling (~`200k rows/s`). Physical-plan inspection (`env.explainSql`) confirms **`0` hash-shuffle exchanges (`HashEx = 0`) across all tiers**, and `v1.7.0` `SQL-OPT-01` (shared CTE CSE + 12 KB Janino stage splitting) + `SQL-OPT-02` (compact unboxed `DECIMAL(18, s)` narrowing) nearly double Big OMG Ch. 11 throughput (`11.9k` → `23.6k rows/s`) and cut `100k` Small execution time in half (`3,739 ms` → `1,826 ms`).

### Apache Kafka Streams 4.1.0 Throughput Breakdown (`KafkaStreamsThroughputBenchmarkTest`)

Single-threaded breakdown on `Traffic Violation` (`50,000` records, `5,000` warmup) isolating raw DMN evaluation and binary Protobuf decoding from `TopologyTestDriver` + Lossless JSON framing:

| Mode (1 Thread, OpenJDK `25.0.2`) | Records | Throughput | Cost / Record | vs. JSON Harness |
| --- | ---: | ---: | ---: | ---: |
| **Binary Protobuf (`DmnProtobufRecordCodec` + Compiled Java)** | `50,000` | **`406,713 rec/s`** | **`2.46 µs`** | **`63.5×`** |
| **Raw Compiled Java (`DmnKafkaStreamsEvaluator`, pre-decoded `Map`)** | `50,000` | **`359,309 rec/s`** | **`2.78 µs`** | **`56.1×`** |
| **Binary Protobuf (`DmnProtobufRecordCodec` + `DmnRuntime` interpreter)** | `50,000` | **`109,829 rec/s`** | **`9.11 µs`** | **`17.2×`** |
| **End-to-End `TopologyTestDriver` + Lossless JSON + `dmn.outcome/1` + 5 headers** | `20,000` | `6,401 rec/s` | `156.22 µs` | `1.0×` |

### Microsoft KQL (`dmn-generator-kql`) Codegen & Kustainer Benchmark (`DmnKqlKustainerBenchmarkTest`)

- **32-rule balanced binary range-tree `iff(...)` + 8-way vectorized `in (...)` hash-set codegen:** **`548.5 µs/compile`** (`1,823 compiles/s`, `4,510`-char KQL output, `0` Azure SDK deps, `3,439 / 3,439` native TCK lowering).
- **Live Kustainer (`kustainer-linux`) `100,000`-row columnar benchmark:** `DmnKqlKustainerBenchmarkTest.measuresLiveKustainerColumnarThroughputWhenDockerAvailable` runs live on Docker-enabled Linux CI runners and auto-skips on hosts without Docker Desktop.

---

## 6. Reproducibility & Verification Commands

All numbers are reproducible directly from this repository:

```bash
# 1. Standalone Rust 3-tier parity-gated benchmark (1,000 vectors/tier + typed & slots)
python tools/benchmark_rust_tiers.py

# 2. Full 3,439-case official OMG DMN Rust TCK verification
./dmn-generator-rust/target/release/dmn-rust-tck-runner target/rust-tck-3407

# 3. Full 3,439-case official OMG DMN Java TCK verification (generated-java & interpreter)
mvn -Ptck -pl dmn-tck-runner -Dtest=OfficialTckSuiteTest -Dtck.modelVariant=optimized -Dtck.requireFull=true -Dtck.backend=direct-java test
mvn -Ptck -pl dmn-tck-runner -Dtest=OfficialTckSuiteTest -Dtck.modelVariant=optimized -Dtck.requireFull=true -Dtck.backend=interpreter test

# 4. Cross-provider JVM + Pure-CTE Spark SQL differential parity & benchmark suite
mvn -f benchmarks/cross-provider/pom.xml -Pkie,fluxnova,jdmn,sparksql test

# 5. Pure-CTE Spark SQL 4.2.0 batch throughput with parameterized cores, partitions & plan/exec split (0 UDFs)
mvn -pl dmn-generator-sparksql -Dtest=SparkSqlPureCteBatchThroughputTest -Dspark.bench.full=true -Dspark.bench.cores=4 -Dspark.bench.partitions=1,4,8 test

# 6. Pure-CTE Apache Flink 2.3.1 SQL batch/streaming throughput with parallelism sweep & plan inspection (0 UDFs)
mvn -pl dmn-generator-flinksql -Dtest=FlinkSqlPureCteBatchThroughputTest -Dflink.bench.full=true -Dflink.bench.parallelism=1,4 test
```

See also:
- [Enterprise Architect Guide](architect-guide.md)
- [Apache Flink SQL Developer Guide](flink-sql-developer-guide.md)
- [Standalone Rust Generator Guide](rust-generator-guide.md)
- [TCK Conformance Record](../tck-conformance.md)
- [Spark SQL Architecture](../sparksql-architecture.md)
- [Toolkit Assets and Evidence](../architecture/toolkit-assets-and-differentiators.md)
