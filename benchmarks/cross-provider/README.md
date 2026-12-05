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
- **Standalone Rust harness (`tools/benchmark_rust_tiers.py`):** `dmn-compiler-1.3.0-cli.jar` -> DMNIR `v1.0` -> `dmn-generator-rust` (with `R14-02b` stack-inline `Coeff`, zero-alloc `evaluate_into`, borrow-based `field_ref`, zero-alloc `FIRST`/`UNIQUE` tables, short-circuit boolean tests, and `3,437/3,437` official OMG DMN Rust TCK verified) -> `cargo run --release --offline`; zero JVM, zero external crate dependencies; measured on the same host.

| Tier | Engine | Category | Parity | Throughput (ops/s) | Mean Latency (µs/op) | vs. Apache KIE `10.2.0` |
| --- | --- | --- | --- | ---: | ---: | ---: |
| `small-traffic-violation` | **`toolkit-generated-rust` (`evaluate_into`, Native)** | COMPILER (Native) | PASSED (TCK 3,437/3,437) | **3,232,501** | **0.31** | **61.6×** |
| `small-traffic-violation` | **`toolkit-generated-java` (slots, JMH)** | COMPILER (JVM) | PASSED (200/200) | **3,055,541** | **0.33** | **58.2×** |
| `small-traffic-violation` | `toolkit-generated-java` (map, JMH) | COMPILER (JVM) | PASSED (200/200) | 2,671,479 | 0.37 | 50.9× |
| `small-traffic-violation` | `goldmansachs-jdmn-aot-10.2.0` (JMH) | COMPILER (JVM) | PASSED (200/200) | 1,351,425 | 0.74 | 25.8× |
| `small-traffic-violation` | `toolkit-generated-rust` (map, Native) | COMPILER (Native) | PASSED | 1,298,431 | 0.77 | 24.7× |
| `small-traffic-violation` | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 532,792 | 1.88 | 10.2× |
| `small-traffic-violation` | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 52,481 | 19.05 | 1.0× |
| `small-traffic-violation` | `goldmansachs-jdmn-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 2,861 | 349.58 | 0.05× |
| `small-traffic-violation` | `finos-fluxnova-3.1.1` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 521 | 1,918.78 | 0.01× |
| `medium-abigone` | **`toolkit-generated-rust` (`evaluate_into`, Native)** | COMPILER (Native) | PASSED (TCK 3,437/3,437) | **1,092,382** | **0.92** | **175.3×** |
| `medium-abigone` | **`toolkit-generated-java` (slots, JMH)** | COMPILER (JVM) | PASSED (200/200) | **655,999** | **1.52** | **105.3×** |
| `medium-abigone` | `toolkit-generated-java` (map, JMH) | COMPILER (JVM) | PASSED (200/200) | 527,403 | 1.90 | 84.7× |
| `medium-abigone` | `toolkit-generated-rust` (map, Native) | COMPILER (Native) | PASSED | 129,387 | 7.73 | 20.8× |
| `medium-abigone` | `goldmansachs-jdmn-aot-10.2.0` (JMH) | COMPILER (JVM) | PASSED (200/200) | 65,624 | 15.24 | 10.5× |
| `medium-abigone` | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 51,547 | 19.40 | 8.3× |
| `medium-abigone` | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 6,230 | 160.52 | 1.0× |
| `medium-abigone` | `goldmansachs-jdmn-10.2.0` | INTERPRETER (JVM) | PASSED (200/200) | 1,305 | 766.37 | 0.2× |
| `medium-abigone` | `finos-fluxnova-3.1.1` | INTERPRETER (JVM) | `UNSUPPORTED_CONSTRUCT` (DMN-02003) | — | — | — |
| `big-ch11-loan-origination` | **`toolkit-generated-java` (map/slots, JMH)** | COMPILER (JVM) | PASSED (200/200) | **61,630** | **16.23** | **54.4×** |
| `big-ch11-loan-origination` | `toolkit-interpreter` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 30,068 | 33.26 | 26.5× |
| `big-ch11-loan-origination` | **`toolkit-generated-rust` (`evaluate_into`, Native)** | COMPILER (Native) | PASSED (TCK 3,437/3,437) | **24,545** | **40.74** | **21.7×** |
| `big-ch11-loan-origination` | `toolkit-generated-rust` (map, Native) | COMPILER (Native) | PASSED | 19,509 | 51.26 | 17.2× |
| `big-ch11-loan-origination` | `apache-kie-10.2.0` (JMH) | INTERPRETER (JVM) | PASSED (200/200) | 1,133 | 882.23 | 1.0× |
| `big-ch11-loan-origination` | `goldmansachs-jdmn-aot-10.2.0` | COMPILER (JVM) | `UNSUPPORTED_CONSTRUCT` (`Affordability calculation` BKM codegen failure) | — | — | — |
| `big-ch11-loan-origination` | `goldmansachs-jdmn-10.2.0` | INTERPRETER (JVM) | `MISMATCH` (`Applicant data` parser error -> `null`) | — | — | — |
| `big-ch11-loan-origination` | `finos-fluxnova-3.1.1` | INTERPRETER (JVM) | `UNSUPPORTED_CONSTRUCT` (DMN-02004, BKMs) | — | — | — |

### Key Takeaways
1. **Standalone Rust (`dmn-generator-rust` `evaluate_into`, `R14-02b`, 3,437/3,437 TCK verified) takes #1 overall on Small and Medium with zero JVM:** **3.23M ops/s (0.31 µs)** on Small (**6.35×** vs `1.3.0` Rust, faster than forked JMH Generated Java, **2.39×** faster than jDMN AOT, **61.6×** faster than Apache KIE `10.2.0`), **1.09M ops/s (0.92 µs — sub-microsecond!)** on Apache KIE's 21-decision `abigone.dmn` (**13.96×** vs `1.3.0` Rust, **1.67× faster than forked JMH Generated Java**, **16.6×** faster than jDMN AOT, **175.3×** faster than Apache KIE `10.2.0`), and **22.1k ops/s (45.15 µs)** on OMG Chapter 11 (**1.96×** vs `1.3.0` Rust, **19.5×** faster than KIE).
2. **Toolkit Generated Java (`dmn-generator-java`, forked JMH) dominates all JVM engines and leads Big (`OMG Ch. 11`):** **3.06M ops/s (0.33 µs)** on Small (**2.26×** vs jDMN AOT, **58.2×** vs KIE), **656k ops/s (1.52 µs)** on Medium (**10.0×** vs jDMN AOT, **105.3×** vs KIE), and **61.6k ops/s (16.23 µs)** on OMG Ch. 11 (**54.4×** faster than Apache KIE `10.2.0`, while jDMN AOT/Interpreter and Fluxnova fail).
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
