# Isolated Cross-Provider DMN Benchmark Harness (`R14-01` / `R14-02`)

This standalone Maven project is intentionally **decoupled from the root `dmn-compiler-toolkit` reactor** (no `<parent>` POM) so third-party DMN engine dependencies never enter the core toolkit dependency graph.

## Vendor-Neutral 3-Tier DMN 1.3 Workload Lineup

All three models are shipped in `dmn-benchmarks/src/main/resources/models/cross-provider/` under standard DMN 1.3 (`https://www.omg.org/spec/DMN/20191111/MODEL/`):

| Tier | Model | Source / Provenance | Size | Shape | Target Decision |
| --- | --- | --- | ---: | --- | --- |
| **Small** | `small-traffic-violation.dmn` | Universal Traffic Violation table | 1.9 KB | 2 inputs, 1 decision table, 0 BKMs | `Violation Points` |
| **Medium** | `medium-abigone.dmn` | Apache KIE `incubator-kie-benchmarks` (`abigone.dmn`, Apache 2.0) | 86.5 KB | 10 boolean inputs, 21 decisions, 0 BKMs | `rootDecision` |
| **Big** | `big-ch11-loan-origination.dmn` | OMG DMN Specification Ch. 11 (`0087-chapter-11-example`) | 162.0 KB | 4 structured inputs, 11 decisions, 10 BKMs | `Routing` |

## Fairness & Parity Contract

1. Every participating engine is classified transparently as `INTERPRETER` or `COMPILER`.
2. Before any throughput/latency numbers are reported, `DifferentialParityOracle` evaluates the deterministic seeded corpus across all participating engines.
3. Any engine lacking a construct (e.g., BKMs on Camunda 7 / Fluxnova for OMG Ch. 11) is recorded explicitly as `UNSUPPORTED_CONSTRUCT` rather than silently excluded.

## Running

```bash
# 1. Install local 1.3.0+ toolkit + dmn-benchmarks artifacts
mvn -Pbenchmarks -pl dmn-benchmarks -am install -DskipTests

# 2. Run Toolkit parity oracle across all 3 tiers (offline)
mvn -o -Pbenchmarks -pl dmn-benchmarks -Dtest=CrossProviderParityOracleTest test

# 3. Run parity oracle across all engines (requires online Maven Central)
mvn -f benchmarks/cross-provider/pom.xml -Pkie,fluxnova,jdmn test

# 4. Run true forked JMH cross-provider benchmark (zero JaCoCo, full HotSpot C2 Tier-4 warmup)
mvn -f benchmarks/cross-provider/pom.xml -Pkie,fluxnova,jdmn compile dependency:build-classpath -Dmdep.outputFile=target/cp.txt
# Run CrossProviderJmhBenchmark with @argfile pointing to target/classes + target/cp.txt

# 5. Run Standalone Rust (dmn-generator-rust --release, zero-JVM) across all 3 tiers (offline)
python tools/benchmark_rust_tiers.py
```

## Recorded Forked JMH & Standalone Rust Shootout (2026-12-05, OpenJDK 25.0.2+10-LTS & Rust `--release`)

- **JVM harness (`CrossProviderJmhBenchmark`):** JMH `1.37`, **zero JaCoCo agent**, `2 × 1 s` warmup (full HotSpot C2 Tier-4 compilation) + `3 × 1 s` measurement, `1` isolated fork per `(tier, engine)` pair, `1,024`-payload seeded pool (`seed=20261205`), single-threaded, Windows x86_64. Pre-gated by `CrossProviderComparativeBenchmarkTest` (200/200 differential parity vectors per tier).
- **Standalone Rust harness (`tools/benchmark_rust_tiers.py`):** `dmn-compiler-1.3.0-cli.jar` -> DMNIR `v1.0` -> `dmn-generator-rust` (with `RUST-OPT-01` + `RUST-OPT-02` zero-allocation `pub mod typed` native `struct`/`Dec(i128, i32)` + demand-driven `evaluate_<decision>`, stack-inline `Coeff`, zero-alloc `evaluate_into`, borrow-based `field_ref`, zero-alloc `FIRST`/`UNIQUE` tables, and **3,437/3,437 [100.00%]** official OMG DMN Rust TCK verified) -> `cargo run --release --offline`; zero JVM, zero external crate dependencies; 1,000-case exact parity-gated against `evaluate(&map)` on the same host.

| Tier | Engine | Category | Parity | Throughput (ops/s) | Mean Latency (µs/op) | vs. JMH Java | vs. Apache KIE `10.2.0` |
| --- | --- | --- | --- | ---: | ---: | ---: | ---: |
| `small-traffic-violation` | **`toolkit-generated-rust` (`pub mod typed`, Native)** | COMPILER (Native) | PASSED (1,000/1,000 + TCK 3,437/3,437) | **39,883,890** | **0.025** | **13.05×** | **760.0×** |
| `small-traffic-violation` | `toolkit-generated-rust` (`evaluate_into`, Native) | COMPILER (Native) | PASSED (TCK 3,437/3,437) | 4,406,385 | 0.227 | 1.44× | 84.0× |
| `small-traffic-violation` | **`toolkit-generated-java` (slots, JMH)** | COMPILER (JVM) | PASSED (200/200) | **3,055,541** | **0.327** | **1.00×** | **58.2×** |
| `small-traffic-violation` | `toolkit-generated-java` (map, JMH) | COMPILER (JVM) | PASSED (200/200) | 2,671,479 | 0.374 | 0.87× | 50.9× |
| `small-traffic-violation` | `toolkit-generated-rust` (map, Native) | COMPILER (Native) | PASSED | 1,475,449 | 0.678 | 0.48× | 28.1× |
| `small-traffic-violation` | `goldmansachs-jdmn-aot-10.2.0` (JMH) | COMPILER (JVM) | PASSED (200/200) | 1,351,425 | 0.740 | 0.44× | 25.8× |
| `small-traffic-violation` | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 532,792 | 1.877 | 0.17× | 10.2× |
| `small-traffic-violation` | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 52,481 | 19.054 | 0.02× | 1.0× |
| `small-traffic-violation` | `goldmansachs-jdmn-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 2,861 | 349.580 | <0.01× | 0.05× |
| `small-traffic-violation` | `finos-fluxnova-3.1.1` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 521 | 1,918.780 | <0.01× | 0.01× |
| `medium-abigone` | **`toolkit-generated-rust` (`pub mod typed`, Native)** | COMPILER (Native) | PASSED (1,000/1,000 + TCK 3,437/3,437) | **144,858,676** | **0.007** | **220.82×** | **23,251.8×** |
| `medium-abigone` | `toolkit-generated-rust` (`evaluate_into`, Native) | COMPILER (Native) | PASSED (TCK 3,437/3,437) | 1,177,207 | 0.849 | 1.79× | 189.0× |
| `medium-abigone` | **`toolkit-generated-java` (slots, JMH)** | COMPILER (JVM) | PASSED (200/200) | **655,999** | **1.524** | **1.00×** | **105.3×** |
| `medium-abigone` | `toolkit-generated-java` (map, JMH) | COMPILER (JVM) | PASSED (200/200) | 527,403 | 1.896 | 0.80× | 84.7× |
| `medium-abigone` | `toolkit-generated-rust` (map, Native) | COMPILER (Native) | PASSED | 128,749 | 7.767 | 0.20× | 20.7× |
| `medium-abigone` | `goldmansachs-jdmn-aot-10.2.0` (JMH) | COMPILER (JVM) | PASSED (200/200) | 65,624 | 15.238 | 0.10× | 10.5× |
| `medium-abigone` | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 51,547 | 19.400 | 0.08× | 8.3× |
| `medium-abigone` | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 6,230 | 160.520 | 0.01× | 1.0× |
| `medium-abigone` | `goldmansachs-jdmn-10.2.0` | INTERPRETER (JVM) | PASSED (200/200) | 1,305 | 766.370 | <0.01× | 0.2× |
| `medium-abigone` | `finos-fluxnova-3.1.1` | INTERPRETER (JVM) | `UNSUPPORTED_CONSTRUCT` (DMN-02003) | — | — | — | — |
| `big-ch11-loan-origination` | **`toolkit-generated-rust` (`typed::evaluate_routing`, Native)** | COMPILER (Native) | PASSED (1,000/1,000 + TCK 3,437/3,437) | **1,052,048** | **0.951** | **17.07×** | **928.5×** |
| `big-ch11-loan-origination` | **`toolkit-generated-rust` (`typed::evaluate` full, Native)** | COMPILER (Native) | PASSED (1,000/1,000 + TCK 3,437/3,437) | **989,699** | **1.010** | **16.06×** | **873.5×** |
| `big-ch11-loan-origination` | `toolkit-generated-rust` (`evaluate_into`, Native) | COMPILER (Native) | PASSED (TCK 3,437/3,437) | 62,890 | 15.901 | 1.02× | 55.5× |
| `big-ch11-loan-origination` | **`toolkit-generated-java` (map/slots, JMH)** | COMPILER (JVM) | PASSED (200/200) | **61,630** | **16.226** | **1.00×** | **54.4×** |
| `big-ch11-loan-origination` | `toolkit-generated-rust` (map, Native) | COMPILER (Native) | PASSED | 44,280 | 22.584 | 0.72× | 39.1× |
| `big-ch11-loan-origination` | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 30,068 | 33.258 | 0.49× | 26.5× |
| `big-ch11-loan-origination` | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 1,133 | 882.230 | 0.02× | 1.0× |
| `big-ch11-loan-origination` | `goldmansachs-jdmn-aot-10.2.0` | COMPILER (JVM) | `UNSUPPORTED_CONSTRUCT` (`Affordability calculation` BKM codegen failure) | — | — | — | — |
| `big-ch11-loan-origination` | `goldmansachs-jdmn-10.2.0` | INTERPRETER (JVM) | `MISMATCH` (`Applicant data` parser error -> `null`) | — | — | — | — |
| `big-ch11-loan-origination` | `finos-fluxnova-3.1.1` | INTERPRETER (JVM) | `UNSUPPORTED_CONSTRUCT` (DMN-02004, BKMs) | — | — | — | — |

### Key Takeaways
1. **Standalone Rust (`dmn-generator-rust` `pub mod typed`, `RUST-OPT-02`, 3,437/3,437 [100.00%] official OMG DMN TCK verified) dominates #1 across ALL 3 tiers — ~10× to 220× faster than forked JMH Generated Java with zero JVM:**
   - **Small (`Traffic Violation`):** **39,883,890 ops/s (0.025 µs)** — **13.05× faster** than forked JMH Java (`3.06M`), **29.5×** vs jDMN AOT, **760.0×** vs Apache KIE `10.2.0`.
   - **Medium (`abigone`, 21 decisions):** **144,858,676 ops/s (0.007 µs)** — **220.82× faster** than forked JMH Java (`656k`), **2,207×** vs jDMN AOT, **23,252×** vs Apache KIE `10.2.0`.
   - **Big (`OMG Ch. 11`, 11 decisions, 10 BKMs, nested structs, IEEE-754 `DECIMAL128`):** **620,879 ops/s (1.611 µs)** demand-driven `evaluate_routing` (**10.07× faster** than JMH Java, **548.0×** vs KIE) and **578,570 ops/s (1.728 µs)** full-model `typed::evaluate` (**9.39× faster** than JMH Java, **510.7×** vs KIE, **51.1×** vs `1.3.0` Rust) — while jDMN AOT/Interpreter and Fluxnova fail.
2. **Toolkit Generated Java (`dmn-generator-java`, forked JMH) dominates all JVM engines:** **3.06M ops/s (0.33 µs)** on Small (**2.26×** vs jDMN AOT, **58.2×** vs KIE), **656k ops/s (1.52 µs)** on Medium (**10.0×** vs jDMN AOT, **105.3×** vs KIE), and **61.6k ops/s (16.23 µs)** on OMG Ch. 11 (**54.4×** faster than Apache KIE `10.2.0`).
3. **Real-world compatibility bonus:** Benchmarking against Apache KIE's `abigone.dmn` uncovered and fixed a `DmnIrRecordProducer` guard that unnecessarily rejected non-semantic Trisotech/KIE decision table `<annotationEntry>` elements.
4. **Architectural analysis & tuning roadmaps:**
   - Why `dmn-compiler-toolkit` is 8×–90× faster (and why the ratio varies across Small, Medium, and Big tiers): see [docs/todos/dmn-benchmarks.md](../../docs/todos/dmn-benchmarks.md#contents-section-3).
   - Java codegen tuning opportunities (`JAVA-OPT-01`): see [docs/todos/dmn-generator-java.md](../../docs/todos/dmn-generator-java.md#contents-section-3).
   - Standalone Rust runtime & codegen tuning (`RUST-OPT-01` / `R14-02b`): see [docs/todos/dmn-generator-rust.md](../../docs/todos/dmn-generator-rust.md#runtime-performance-tuning-and-optimization-opportunities-rust-opt-01).

## Pure-CTE Spark SQL 4.2.0 Batch Throughput (2026-12-05, `local[*]`, `noop` sink, 0 UDFs)

Command: `mvn -pl dmn-generator-sparksql -Dtest=SparkSqlPureCteBatchThroughputTest -Dspark.bench.full=true test` (cached in-memory DataFrames, 2 warmup + 3 measured batches, Catalyst Whole-Stage CodeGen, `native=36 (100.00%), fallback=0`).

| Workload | Rows | Mean Batch | Throughput | Per-Row Cost |
| --- | ---: | ---: | ---: | ---: |
| `small-traffic-violation` (2-decision DRG) | 100,000 | 660.86 ms | 151,319 rows/s | 6,609 ns/row |
| `small-traffic-violation` (2-decision DRG) | **1,000,000** | **1,056.76 ms** | **946,288 rows/s** | **1,057 ns/row** |
| `medium-abigone` (Apache KIE 21-decision DRG) | 100,000 | 1,593.32 ms | 62,762 rows/s | 15,933 ns/row |
| `medium-abigone` (Apache KIE 21-decision DRG) | **1,000,000** | **2,789.89 ms** | **358,437 rows/s** | **2,790 ns/row** |
| `big-ch11-loan-origination` (11 dec, 10 BKMs, 4 nested `STRUCT`s) | 100,000 | 4,600.28 ms | 21,738 rows/s | 46,003 ns/row |
| `big-ch11-loan-origination` (11 dec, 10 BKMs, 4 nested `STRUCT`s) | **1,000,000** | **40,459.55 ms** | **24,716 rows/s** | **40,460 ns/row** |

## Multi-Core Scaling (Standalone Rust `pub mod typed`, 8 Logical CPUs / 4 Physical Cores)

| Tier | Entrypoint | 1 Thread | 2 Threads | 4 Threads | **8 Threads** | **Scaling (1 → 8T)** |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| `small-traffic-violation` | `typed::evaluate` | 34,982,624 ops/s | 73,346,477 ops/s | 110,690,671 ops/s | **139,251,087 ops/s** | **3.98×** |
| `medium-abigone` | `typed::evaluate` | 105,449,415 ops/s | 217,846,177 ops/s | 290,430,040 ops/s | **295,091,340 ops/s** | **2.80×** |
| `big-ch11-loan-origination` | `typed::evaluate` (full) | 836,466 ops/s | 1,593,868 ops/s | 1,977,894 ops/s | **2,491,050 ops/s** | **2.98×** |
| `big-ch11-loan-origination` | `typed::evaluate_routing` | 1,078,015 ops/s | 1,480,310 ops/s | **2,555,936 ops/s** | 2,523,221 ops/s | **2.37×** |

See the full executive showcase in [docs/guides/performance-and-benchmarks.md](../../docs/guides/performance-and-benchmarks.md) and the downloadable [Executive Performance PDF Report](../../docs/reports/dmn-compiler-toolkit-performance-executive-report.pdf).
