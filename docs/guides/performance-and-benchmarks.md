# Performance & Cross-Provider Benchmarks (Java, Rust & Spark SQL)

Last verified: 2026-12-05 (`feature/prep-rel-v1_4`, OpenJDK `25.0.2+10-LTS`, JMH `1.37`, Rust `--release --offline`, Spark `4.2.0`).

The **DMN Compiler Toolkit** delivers category-defining execution speed on **both the JVM (`dmn-generator-java`) and Native Rust (`dmn-generator-rust`)**, backed by **100.00% (`3,437 / 3,437`) official OMG DMN TCK conformance** across all execution backends and **differential parity gates** on every benchmark tier.

---

## Executive Highlights

| Asset | Verified Proof Point | Strategic Value |
| --- | --- | --- |
| **Generated Java (`dmn-generator-java`)** | **#1 JVM DMN Engine** across Small (`3.06M ops/s`), Medium (`656k ops/s`), and Big OMG Ch. 11 (`61.6k ops/s`) | **54.4×–105.3× faster** than Apache KIE `10.2.0`, **2.3×–10.0× faster** than Goldman Sachs jDMN AOT `10.2.0`, **5,865× faster** than FINOS Fluxnova `3.1.1`; passes OMG Ch. 11 where jDMN and Fluxnova fail |
| **Standalone Rust (`dmn-generator-rust`, `pub mod typed`)** | **#1 Overall (1 Thread):** Small **`39.88M ops/s`** (`0.025 µs`), Medium **`144.86M ops/s`** (`0.007 µs`), Big OMG Ch. 11 **`1,052,048 ops/s`** (`0.951 µs` — sub-microsecond!) | **13.05×–220.82× faster** than forked JMH Generated Java, **760×–23,252× faster** than Apache KIE `10.2.0`; **zero JVM**, **zero external crates**, **zero heap allocations**, **3,437/3,437 TCK PASS** |
| **Multi-Core Rust Scaling (4–8 Threads / 4 Physical Cores)** | **2.56M OMG Ch. 11 loan originations/sec**, **139.3M Small ops/sec**, **295.1M Medium ops/sec** | Stateless, lock-free, GC-free native execution scaling cleanly across physical cores (**~35M–40M+ OMG Ch. 11 ops/sec** projected on a 64-core server node) |
| **Pure-CTE Spark SQL (`dmn-generator-sparksql`)** | **946k rows/s** (Small), **358k rows/s** (Medium), **52k rows/s** (Big OMG Ch. 11) with **0 UDFs** | 100% native Catalyst Whole-Stage CodeGen SQL (`native=100%, fallback=0`), **600/600 exact parity**, zero JVM/Python UDF serialization tax |

> **Downloadable Executive PDF Report:** [dmn-compiler-toolkit-performance-executive-report.pdf](../reports/dmn-compiler-toolkit-performance-executive-report.pdf)

---

## 1. Why Generated Java (`dmn-generator-java`) Is a Major JVM Asset

Enterprise JVM platforms (Spring Boot, Quarkus, Kafka Streams, Flink, high-throughput payment and underwriting microservices) need **zero-compromise DMN 1.5/1.6 compliance** inside the JVM without paying interpreter overhead:

- **#1 on every tier among all JVM engines** (measured under true forked JMH `1.37`, zero JaCoCo, full HotSpot C2 Tier-4 warmup):
  - **Small (`Traffic Violation`):** **3,055,541 ops/s (0.327 µs)** — **2.26×** faster than jDMN AOT `10.2.0`, **58.2×** faster than Apache KIE `10.2.0`, **5,865×** faster than FINOS Fluxnova `3.1.1`.
  - **Medium (`abigone.dmn`, 21 decisions):** **655,999 ops/s (1.524 µs)** — **10.0×** faster than jDMN AOT `10.2.0`, **105.3×** faster than Apache KIE `10.2.0` (Fluxnova fails with `DMN-02003`).
  - **Big (`OMG Ch. 11 Loan Origination`, 11 decisions, 10 BKMs, nested structs, exact `DECIMAL128`):** **61,630 ops/s (16.226 µs)** — **54.4×** faster than Apache KIE `10.2.0`, while Goldman Sachs jDMN AOT, jDMN Interpreter, and FINOS Fluxnova all fail or mismatch.
- **Even our Toolkit Interpreter (`dmn-runtime`) beats every third-party interpreter:** `532.8k ops/s` (Small), `51.5k ops/s` (Medium), and `30.1k ops/s` (Big OMG Ch. 11 — **26.5×** faster than Apache KIE `10.2.0`).
- **Architectural edge:** Compiles DMN XML / `.decision` DSL once into flat `int`-indexed slot IR, runs static constant-folding & rule pruning (`dmn-optimizer`), and emits direct HotSpot-friendly Java bytecode with zero XML/AST traversal and zero reflection in hot paths.

---

## 2. Why Standalone Rust (`dmn-generator-rust` `pub mod typed`) Is a Category Breakthrough

For ultra-low-latency trading, payment screening, fraud scoring, edge/sidecar microservices, WebAssembly, and cost-sensitive cloud deployments where JVM startup, memory footprint, and GC tail latency are unacceptable:

- **10.07× to 220.82× faster than forked JMH Generated Java on a single core:**
  - **Small (`Traffic Violation`):** **39,883,890 ops/s (0.025 µs = 25 ns)** — **13.05×** faster than JMH Java, **760.0×** faster than Apache KIE `10.2.0`.
  - **Medium (`abigone.dmn`, 21 decisions):** **144,858,676 ops/s (0.007 µs = 7 ns)** — **220.82×** faster than JMH Java, **23,251.8×** faster than Apache KIE `10.2.0`.
  - **Big (`OMG Ch. 11 Loan Origination`, 11 decisions, 10 BKMs):** **620,879 ops/s (1.611 µs)** demand-driven (`typed::evaluate_routing`, **10.07×** faster than JMH Java, **548.0×** faster than Apache KIE `10.2.0`) and **578,570 ops/s (1.728 µs)** full model (`typed::evaluate`, **9.39×** faster than JMH Java).
- **Zero-allocation, zero-dependency architecture (`RUST-OPT-02`):**
  - Emits native `Copy` Rust structs (`Rec0..RecN`, `Inputs`, `Outputs`), binary `Dec { m: i128, s: i32 }` registers, stack-only 256-bit chunked `mul_u128_trim34`, 9-/5-/4-digit `dec_div_opt` with fused `rem -= q * div`, zero-allocation `COLLECT SUM` stack accumulators, and demand-driven `evaluate_<decision>(&Inputs)`.
  - Generated crates have **empty `[dependencies]`** (zero third-party Cargo crates, zero `unsafe`), **zero JVM**, and retain the full `evaluate(&BTreeMap)` API verified at **3,437 / 3,437 (100.00%)** on the official OMG DMN TCK.

---

## 3. Complete 8-Engine Cross-Provider Shootout (Single-Threaded)

| Tier | Engine | Category | Parity Gate | Throughput | Latency (µs/op) | vs. JMH Java | vs. Apache KIE `10.2.0` |
| --- | --- | --- | --- | ---: | ---: | ---: | ---: |
| **Small** | **`toolkit-generated-rust` (`pub mod typed`)** | COMPILER (Native) | PASSED (`1,000` + TCK `3,437`) | **39,883,890 ops/s** | **0.025** | **13.05×** | **760.0×** |
| Small | `toolkit-generated-rust` (`evaluate_into`) | COMPILER (Native) | PASSED (TCK `3,437`) | 4,406,385 ops/s | 0.227 | 1.44× | 84.0× |
| **Small** | **`toolkit-generated-java` (slots, JMH)** | COMPILER (JVM) | PASSED (`200/200`) | **3,055,541 ops/s** | **0.327** | **1.00×** | **58.2×** |
| Small | `goldmansachs-jdmn-aot-10.2.0` (JMH) | COMPILER (JVM) | PASSED (`200/200`) | 1,351,425 ops/s | 0.740 | 0.44× | 25.8× |
| Small | `spark-sql-4.2.0-pure-cte` (1M batch, 0 UDFs) | COMPILER (Spark) | PASSED (`200/200`) | 946,288 rows/s | 1.057 | 0.31× | 18.0× |
| Small | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 532,792 ops/s | 1.877 | 0.17× | 10.2× |
| Small | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 52,481 ops/s | 19.054 | 0.02× | 1.0× |
| Small | `goldmansachs-jdmn-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 2,861 ops/s | 349.580 | <0.01× | 0.05× |
| Small | `finos-fluxnova-3.1.1` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 521 ops/s | 1,918.780 | <0.01× | 0.01× |
| **Medium** | **`toolkit-generated-rust` (`pub mod typed`)** | COMPILER (Native) | PASSED (`1,000` + TCK `3,437`) | **144,858,676 ops/s** | **0.007** | **220.82×** | **23,251.8×** |
| Medium | `toolkit-generated-rust` (`evaluate_into`) | COMPILER (Native) | PASSED (TCK `3,437`) | 1,177,207 ops/s | 0.849 | 1.79× | 189.0× |
| **Medium** | **`toolkit-generated-java` (slots, JMH)** | COMPILER (JVM) | PASSED (`200/200`) | **655,999 ops/s** | **1.524** | **1.00×** | **105.3×** |
| Medium | `spark-sql-4.2.0-pure-cte` (1M batch, 0 UDFs) | COMPILER (Spark) | PASSED (`200/200`) | 358,437 rows/s | 2.790 | 0.55× | 57.5× |
| Medium | `goldmansachs-jdmn-aot-10.2.0` (JMH) | COMPILER (JVM) | PASSED (`200/200`) | 65,624 ops/s | 15.238 | 0.10× | 10.5× |
| Medium | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 51,547 ops/s | 19.400 | 0.08× | 8.3× |
| Medium | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 6,230 ops/s | 160.520 | 0.01× | 1.0× |
| Medium | `goldmansachs-jdmn-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 1,305 ops/s | 766.370 | <0.01× | 0.2× |
| Medium | `finos-fluxnova-3.1.1` | INTERPRETER (JVM) | `UNSUPPORTED` (`DMN-02003`) | — | — | — | — |
| **Big (Ch. 11)** | **`toolkit-generated-rust` (`typed::evaluate_routing`)** | COMPILER (Native) | PASSED (`1,000` + TCK `3,437`) | **1,052,048 ops/s** | **0.951** | **17.07×** | **928.5×** |
| **Big (Ch. 11)** | **`toolkit-generated-rust` (`typed::evaluate` full)** | COMPILER (Native) | PASSED (`1,000` + TCK `3,437`) | **989,699 ops/s** | **1.010** | **16.06×** | **873.5×** |
| Big (Ch. 11) | `toolkit-generated-rust` (`evaluate_into`) | COMPILER (Native) | PASSED (TCK `3,437`) | 62,890 ops/s | 15.901 | 1.02× | 55.5× |
| **Big (Ch. 11)** | **`toolkit-generated-java` (map/slots, JMH)** | COMPILER (JVM) | PASSED (`200/200`) | **61,630 ops/s** | **16.226** | **1.00×** | **54.4×** |
| Big (Ch. 11) | `spark-sql-4.2.0-pure-cte` (100k batch, 0 UDFs) | COMPILER (Spark) | PASSED (`200/200`) | 52,121 rows/s | 19.186 | 0.85× | 46.0× |
| Big (Ch. 11) | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 30,068 ops/s | 33.258 | 0.49× | 26.5× |
| Big (Ch. 11) | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (`200/200`) | 1,133 ops/s | 882.230 | 0.02× | 1.0× |
| Big (Ch. 11) | `goldmansachs-jdmn-aot-10.2.0` | COMPILER (JVM) | `UNSUPPORTED` (BKM) | — | — | — | — |
| Big (Ch. 11) | `goldmansachs-jdmn-10.2.0` | INTERPRETER (JVM) | `MISMATCH` (`null`) | — | — | — | — |
| Big (Ch. 11) | `finos-fluxnova-3.1.1` | INTERPRETER (JVM) | `UNSUPPORTED` (`DMN-02004`) | — | — | — | — |

---

## 4. Multi-Core Scaling (Standalone Rust `pub mod typed`)

Measured on an **8 logical-CPU (4 physical cores × 2 SMT)** Windows x86_64 host with synchronized `std::sync::Barrier` across `1 / 2 / 4 / 8` threads:

| Tier | Entrypoint | 1 Thread | 2 Threads | 4 Threads | **8 Threads** | **Scaling (1 → 8T)** |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| **Small (`Traffic Violation`)** | `typed::evaluate` | 34,982,624 ops/s | 73,346,477 ops/s | 110,690,671 ops/s | **139,251,087 ops/s** | **3.98×** |
| **Medium (`abigone`, 21 dec)** | `typed::evaluate` | 105,449,415 ops/s | 217,846,177 ops/s | 290,430,040 ops/s | **295,091,340 ops/s** | **2.80×** |
| **Big (`OMG Ch. 11`, full)** | `typed::evaluate` | 836,466 ops/s | 1,593,868 ops/s | 1,977,894 ops/s | **2,491,050 ops/s** | **2.98×** |
| **Big (`OMG Ch. 11`, routing)** | `typed::evaluate_routing` | 1,078,015 ops/s | 1,480,310 ops/s | **2,555,936 ops/s** | 2,523,221 ops/s | **2.37×** |

### Single-Core Batch Throughput (`evaluate_batch`, `RUST-OPT-03` Levers #3 & #4)

| Tier | Portable `--release` (`lto="thin"`) | `-C target-cpu=native` (AVX2/BMI2) | vs. Forked JMH Java | vs. Apache KIE `10.2.0` |
| --- | ---: | ---: | ---: | ---: |
| **Small (`Traffic Violation`)** | **68,986,546 ops/s (`0.014 µs`)** | 42,712,737 ops/s (`0.023 µs`, pre-L2) | **22.58×** | **1,314.5×** |
| **Medium (`abigone`, 21 dec)** | 133,855,190 ops/s (`0.007 µs`) | **263,224,394 ops/s (`0.004 µs`)** | **401.26×** | **42,251.1×** |
| **Big (`OMG Ch. 11`, full / routing)** | **1,211,640 (full) / 1,384,766 (routing batch) ops/s (`0.722 µs`)** | 1,078,072 ops/s (`0.928 µs`, pre-17d) | **22.47×** | **1,222.2×** |

### Anti-Bias Verification: 100,000 Unique Worst-Case Random Payloads (`big-ch11-loan-origination`)

To rule out L2-cache residency, branch-predictor warming, or terminating-rate effects (`0.045 / 12 = 0.00375`, `Term = 36` in the shared cross-provider pool), Standalone Rust was also measured on a **single pass over 100,000 completely unique, never-repeated random payloads** (random repeating `Rate / 12` across `2.50%–9.99%`, random `Term` across `12–360` months, and all enum fields randomized):

| Workload (`big-ch11-loan-origination`, 1 Thread) | Throughput | Mean Latency | Notes |
| --- | ---: | ---: | --- |
| Shared cross-provider pool (`1,000` rows, `Rate=0.045`, `Term=36`) | **1,211,640 (full) / 1,384,766 (routing) ops/s** | **0.825 / 0.722 µs** | Exact apples-to-apples pool used by JMH Java (`61,630 ops/s`), KIE, jDMN, Spark |
| **100,000 UNIQUE worst-case random payloads** (`Rate=2.50%–9.99%`, `Term=12–360m`, all enums random, zero reuse) | **495,385 (full) / 491,995 (routing) ops/s** | **2.019 / 2.033 µs** | Zero payload reuse, spills L2 cache, 34-digit repeating `Rate/12`, ~2× more `pow` steps (`Term` up to 360) |

### Zero-Copy Apache Arrow C Data Interface FFI (`pub mod arrow_ffi`, 0 External Crates)

Generated Rust crates also emit a zero-dependency **`pub mod arrow_ffi`** implementing the official Apache Arrow C Data Interface (`ArrowSchema` + `ArrowArray` with spec-compliant `release` callbacks). Callers from **Python (PyArrow), Polars, DuckDB, Spark, or Java Panama FFM** pass columnar Arrow buffers directly into Rust without JSON/Protobuf serialization or row-by-row marshaling:

| Tier (`10,000`-row Arrow `Struct` batch, 1 Thread) | Parity Gate | Throughput | Latency | vs. JMH Java | vs. Spark SQL |
| --- | --- | ---: | ---: | ---: | ---: |
| **Small (`Traffic Violation`)** | `10,000 / 10,000` PASSED | **31,066,369 rows/s** | **0.032 µs/row** | **10.2×** | **32.8×** |
| **Big (`OMG Ch. 11`, 4 nested `Struct`s, 11 output cols)** | `10,000 / 10,000` PASSED | **756,788 rows/s** | **1.321 µs/row** | **12.3×** | **14.5×** |

---

## 5. How the Performance Was Achieved (Guide for Architects & Engineering Managers)

Every optimization was engineered under two strict governance rules: **(1) zero semantic shortcuts** — all **3,437 / 3,437 (100.00%)** official OMG DMN TCK cases must pass with exact 34-digit IEEE-754 `DECIMAL128` arithmetic, and **(2) zero external runtime dependencies** in generated Rust crates.

| Optimization Phase | Problem Eliminated (Plain Language) | Architectural Technique | Measured Impact (1 Core) |
| --- | --- | --- | --- |
| **AOT Compilation (Java & Rust)** | Traditional DMN engines (KIE, Fluxnova, jDMN Interpreter) re-walk XML/AST trees, parse strings, and look up variables in hash maps on every single request. | Compile DMN XML / `.decision` DSL **once** into flat integer-slot IR (`DMNIR`), fold constants & prune dead rules statically (`dmn-optimizer`), and emit native Java bytecode or Rust code. | **Java:** `54×–105×` faster than Apache KIE `10.2.0` (`3.06M` S / `656k` M / `61.6k` Big). |
| **Phase 1 — Zero-Alloc Generic Runtime (`RUST-OPT-01`)** | Early Rust (`1.3.0`) allocated heap `String`s for every decimal & text value and built `BTreeMap`s + `Vec` buffers per call, making it slower than warm HotSpot JIT. | Replaced heap `String`s with a 22-byte stack-inline `Coeff` (`Number` & `Text`), added borrow-only `bind_cow`/`field_borrow`, eliminated dead context maps, and added flat-slice `evaluate_into`. | Rust overtook JMH Java on all 3 tiers (**5.5×** on Big: `11.3k → 62.9k ops/s`). |
| **Phase 2 — Zero-Allocation Typed API (`RUST-OPT-02`)** | Dynamic `Value` enums and `BTreeMap` record lookups forced every field read to hash/search strings and re-parse ASCII numbers into binary limbs. | Generated **`pub mod typed`** with native `Copy` Rust structs (`Inputs`, `Outputs`, nested `Rec0..RecN`), binary `Dec { m: i128, s: i32 }` registers, demand-driven `evaluate_<decision>`, and stack-only `COLLECT SUM` accumulators — while keeping `evaluate(&BTreeMap)` intact for TCK/dynamic callers. | **10×–221×** faster than JMH Java (`39.9M` S / `144.9M` M / `621k` Big). |
| **Phase 3a — Hardware Integer Division (`RUST-OPT-03` Lever #1)** | Profiling showed **92% of Big OMG Ch. 11 runtime** was spent inside software 128-bit division (`__udivti3`) during financial `PMT` exponentiation & division. | Replaced `__udivti3` with **Möller-Granlund 2-by-1 preinverted integer division** (3 hardware multiplies per step), **2-iteration 17-digit chunking** (all 34 `DECIMAL128` digits in 2 steps), branchless `leading_zeros` digit counting, and 2-step 256-bit trimming. | Big OMG Ch. 11 crossed **sub-microsecond on 1 core** (`621k → 1.24M ops/s`, `0.81 µs`). |
| **Phase 3b — Static `i64` Fast Paths (`RUST-OPT-03` Lever #2)** | Integer/fixed-scale business rules (`Age`, `CreditScore`, `Violation Points`) were paying 128-bit scale-alignment overhead on every comparison and addition. | Added zero-multiply same-scale `dec_add_opt`/`dec_sub_opt` fast paths and static `i64` decision-table specialization (falling back automatically to exact `DECIMAL128` for fractional or huge numbers). | Small jumped **`39.9M → 69.0M ops/s` (`14 ns`, 22.6× vs Java)**; full Big crossed sub-µs (`1.21M ops/s`). |
| **Phase 3c — Batch Slices, Thin LTO & Arrow FFI (`RUST-OPT-03` Levers #3–#4)** | Row-by-row FFI calls and cross-language serialization (JSON/Protobuf) bottleneck high-volume scoring pipelines in Python, Spark, and DuckDB. | Generated zero-bounds-check `evaluate_batch` slices (enabling AVX2 auto-vectorization), `[profile.release] lto="thin", codegen-units=1`, and zero-copy **`pub mod arrow_ffi`** (Apache Arrow C Data Interface). | Medium hit **`263.2M ops/s` (`4 ns`, 401× vs Java)**; Big hit **`1.38M ops/s` (`722 ns`, 22.5× vs Java)**; Arrow FFI hit **`757k rows/s` Big / `31.1M rows/s` Small**. |
| **Pure-CTE Spark SQL (`dmn-generator-sparksql`)** | Running DMN inside Spark via Python/Scala UDFs serializes every row out of Spark's Tungsten memory into JVM/Python objects, destroying cluster throughput. | Compiles DMN directly into 100% native Spark SQL Common Table Expressions (`0` UDFs, `0` fallback), executed inside Spark Catalyst Whole-Stage CodeGen. | **`946k` S / `358k` M / `52k` Big rows/s** with `600/600` exact parity. |

**Key Architectural Takeaway for Leadership:** None of these gains rely on unsafe shortcuts, approximations, or vendor lock-in. The exact same `.dmnir` artifact compiles to **#1 JVM Java**, **#1 Native Rust**, **Pure-CTE Spark SQL**, and **gRPC** — all mathematically verified against the full 3,437-case official OMG DMN TCK.

---

## 6. Reproducibility & Verification Commands

All numbers are reproducible directly from this repository:

```bash
# 1. Standalone Rust 3-tier parity-gated benchmark (1,000 vectors/tier + typed & slots)
python tools/benchmark_rust_tiers.py

# 2. Full 3,437-case official OMG DMN Rust TCK verification
./dmn-generator-rust/target/release/dmn-rust-tck-runner target/rust-tck-3407

# 3. Cross-provider JVM + Pure-CTE Spark SQL differential parity & benchmark suite
mvn -f benchmarks/cross-provider/pom.xml -Pkie,fluxnova,jdmn,sparksql test

# 4. Pure-CTE Spark SQL 4.2.0 1M-row batch throughput (0 UDFs)
mvn -pl dmn-generator-sparksql -Dtest=SparkSqlPureCteBatchThroughputTest -Dspark.bench.full=true test
```

See also:
- [Standalone Rust Generator Guide](rust-generator-guide.md)
- [TCK Conformance Record](../tck-conformance.md)
- [Spark SQL Architecture](../sparksql-architecture.md)
- [Toolkit Assets and Evidence](../architecture/toolkit-assets-and-differentiators.md)
