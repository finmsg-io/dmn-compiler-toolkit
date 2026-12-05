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

# 3. Activate third-party engine profiles (requires online Maven Central)
cd benchmarks/cross-provider
mvn -Pkie,fluxnova,camunda,jdmn test

# 4. Run Standalone Rust (dmn-generator-rust --release, zero-JVM) across all 3 tiers (offline)
python tools/benchmark_rust_tiers.py
```

## Recorded 7-Engine Parity & Throughput Snapshot (2026-12-05, OpenJDK 25.0.2+10-LTS & Rust `--release`)

- **JVM harness:** `mvn -f benchmarks/cross-provider/pom.xml -Pkie,fluxnova,jdmn test` (seed `20261205`, 200 differential parity vectors per tier, 2,000 warmup + 10,000 measured single-threaded evaluations; Windows x86_64).
- **Standalone Rust harness:** `python tools/benchmark_rust_tiers.py` (`dmn-compiler-1.3.0-cli.jar` -> DMNIR `v1.0` -> `dmn-generator-rust` -> `cargo run --release --offline`; zero JVM, zero external runtime dependencies; 2,000 warmup + 10,000 measured single-threaded evaluations on the same host).

| Tier | Engine | Category | Parity | Throughput (ops/s) | Mean Latency (µs/op) | vs. Apache KIE `10.2.0` |
| --- | --- | --- | --- | ---: | ---: | ---: |
| `small-traffic-violation` | **`toolkit-generated-rust` (`evaluate_slots`)** | COMPILER (Native) | PASSED | **883,213** | **1.13** | **87.1×** |
| `small-traffic-violation` | `toolkit-generated-rust` (`evaluate` map) | COMPILER (Native) | PASSED | 593,278 | 1.69 | 58.5× |
| `small-traffic-violation` | **`toolkit-generated-java` (`1.3.0`)** | COMPILER (JVM) | PASSED (200/200) | **546,126** | **1.83** | **53.9×** |
| `small-traffic-violation` | `goldmansachs-jdmn-aot-10.2.0` | COMPILER (JVM) | PASSED (200/200) | 125,270 | 7.98 | 12.4× |
| `small-traffic-violation` | `toolkit-interpreter` (`1.3.0`) | INTERPRETER (JVM) | PASSED (200/200) | 53,431 | 18.72 | 5.3× |
| `small-traffic-violation` | `apache-kie-10.2.0` | INTERPRETER (JVM) | PASSED (200/200) | 10,136 | 98.65 | 1.0× |
| `small-traffic-violation` | `goldmansachs-jdmn-10.2.0` | INTERPRETER (JVM) | PASSED (200/200) | 2,958 | 338.02 | 0.3× |
| `small-traffic-violation` | `finos-fluxnova-3.1.1` | INTERPRETER (JVM) | PASSED (200/200) | 899 | 1,112.65 | 0.1× |
| `medium-abigone` | **`toolkit-generated-rust` (`evaluate_slots`)** | COMPILER (Native) | PASSED | **472,889** | **2.11** | **153.3×** |
| `medium-abigone` | **`toolkit-generated-java` (`1.3.0`)** | COMPILER (JVM) | PASSED (200/200) | **276,643** | **3.61** | **89.7×** |
| `medium-abigone` | `toolkit-generated-rust` (`evaluate` map) | COMPILER (Native) | PASSED | 109,663 | 9.12 | 35.6× |
| `medium-abigone` | `toolkit-interpreter` (`1.3.0`) | INTERPRETER (JVM) | PASSED (200/200) | 45,182 | 22.13 | 14.7× |
| `medium-abigone` | `goldmansachs-jdmn-aot-10.2.0` | COMPILER (JVM) | PASSED (200/200) | 35,096 | 28.49 | 11.4× |
| `medium-abigone` | `apache-kie-10.2.0` | INTERPRETER (JVM) | PASSED (200/200) | 3,084 | 324.25 | 1.0× |
| `medium-abigone` | `goldmansachs-jdmn-10.2.0` | INTERPRETER (JVM) | PASSED (200/200) | 1,305 | 766.37 | 0.4× |
| `medium-abigone` | `finos-fluxnova-3.1.1` | INTERPRETER (JVM) | `UNSUPPORTED_CONSTRUCT` (DMN-02003) | — | — | — |
| `big-ch11-loan-origination` | **`toolkit-generated-java` (`1.3.0`)** | COMPILER (JVM) | PASSED (200/200) | **13,430** | **74.46** | **8.2×** |
| `big-ch11-loan-origination` | **`toolkit-generated-rust` (`evaluate_slots`)** | COMPILER (Native) | PASSED | **12,188** | **82.05** | **7.4×** |
| `big-ch11-loan-origination` | `toolkit-interpreter` (`1.3.0`) | INTERPRETER (JVM) | PASSED (200/200) | 11,677 | 85.64 | 7.1× |
| `big-ch11-loan-origination` | `toolkit-generated-rust` (`evaluate` map) | COMPILER (Native) | PASSED | 11,548 | 86.60 | 7.0× |
| `big-ch11-loan-origination` | `apache-kie-10.2.0` | INTERPRETER (JVM) | PASSED (200/200) | 1,643 | 608.79 | 1.0× |
| `big-ch11-loan-origination` | `goldmansachs-jdmn-aot-10.2.0` | COMPILER (JVM) | `UNSUPPORTED_CONSTRUCT` (`Affordability calculation` BKM codegen failure) | — | — | — |
| `big-ch11-loan-origination` | `goldmansachs-jdmn-10.2.0` | INTERPRETER (JVM) | `MISMATCH` (`Applicant data` parser error -> `null`) | — | — | — |
| `big-ch11-loan-origination` | `finos-fluxnova-3.1.1` | INTERPRETER (JVM) | `UNSUPPORTED_CONSTRUCT` (DMN-02004, BKMs) | — | — | — |

### Key Takeaways
1. **Standalone Rust (`dmn-generator-rust` `evaluate_slots`, `R14-02b`) takes #1 overall on Small and Medium with zero JVM:** **883k ops/s (1.13 µs)** on Small (**1.62× faster than Generated Java**, **7.1× faster than jDMN AOT**, **87.1× faster than Apache KIE `10.2.0`**) and **473k ops/s (2.11 µs)** on Apache KIE's own 21-decision `abigone.dmn` (**6.04× speedup over `1.3.0` Rust**, **1.71× faster than Generated Java**, **13.5× faster than jDMN AOT**, **153.3× faster than Apache KIE `10.2.0`**).
2. **Toolkit Generated Java (`dmn-generator-java`) leads Big (`OMG Ch. 11`) and dominates all JVM engines:** **4.4×–7.9× faster than jDMN AOT** on Small/Medium and **8.2× faster than Apache KIE `10.2.0`** on OMG Ch. 11 (`13.4k` vs `1.6k` ops/s), while Rust `evaluate_slots` is right behind at `12.2k` ops/s (`7.4×` faster than KIE) with sub-millisecond cold start.
3. **Real-world compatibility bonus:** Benchmarking against Apache KIE's `abigone.dmn` uncovered and fixed a `DmnIrRecordProducer` guard that unnecessarily rejected non-semantic Trisotech/KIE decision table `<annotationEntry>` elements.
4. **Architectural analysis & tuning roadmaps:**
   - Why `dmn-compiler-toolkit` is 8×–90× faster (and why the ratio varies across Small, Medium, and Big tiers): see [docs/todos/dmn-benchmarks.md](../../docs/todos/dmn-benchmarks.md#contents-section-3).
   - Java codegen tuning opportunities (`JAVA-OPT-01`): see [docs/todos/dmn-generator-java.md](../../docs/todos/dmn-generator-java.md#contents-section-3).
   - Standalone Rust runtime & codegen tuning (`RUST-OPT-01` / `R14-02b`): see [docs/todos/dmn-generator-rust.md](../../docs/todos/dmn-generator-rust.md#runtime-performance-tuning-and-optimization-opportunities-rust-opt-01).

## Pure-CTE Spark SQL 4.2.0 Batch Throughput (2026-12-05, `local[*]`, `noop` sink, 0 UDFs)

Command: `mvn -pl dmn-generator-sparksql -Dtest=SparkSqlPureCteBatchThroughputTest test` (cached in-memory DataFrames, 2 warmup + 3 measured batches, Catalyst Whole-Stage CodeGen, `native=24 (100.00%), fallback=0`).

| Workload | Rows | Mean Batch | Throughput | Per-Row Cost |
| --- | ---: | ---: | ---: | ---: |
| `small-traffic-violation` (2-decision DRG) | 100,000 | 589.02 ms | 169,773 rows/s | 5,890 ns/row |
| `small-traffic-violation` (2-decision DRG) | **1,000,000** | **993.32 ms** | **1,006,724 rows/s** | **993 ns/row** |
| `medium-abigone` (Apache KIE 21-decision DRG) | 100,000 | 1,357.20 ms | 73,681 rows/s | 13,572 ns/row |
| `medium-abigone` (Apache KIE 21-decision DRG) | **1,000,000** | **2,642.75 ms** | **378,393 rows/s** | **2,643 ns/row** |
