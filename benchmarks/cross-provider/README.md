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
```

## Recorded Parity & Throughput Snapshot (2026-12-05, OpenJDK 25.0.2+10-LTS)

Command: `mvn -f benchmarks/cross-provider/pom.xml -Pkie,fluxnova,jdmn test` (seed `20261205`, 200 parity vectors per tier, 2,000 warmup + 10,000 measured single-threaded evaluations; Windows x86_64). Note: `goldmansachs-jdmn-10.2.0` is measured here in interpreter mode (AOT compiled jDMN and Standalone Rust `dmn-generator-rust` adapters will be added for full JMH comparison).

| Tier | Engine | Category | Parity (200 vectors) | Throughput (ops/s) | Mean Latency (µs/op) |
| --- | --- | --- | --- | ---: | ---: |
| `small-traffic-violation` | `toolkit-generated-java` (`1.3.0`) | COMPILER | PASSED (200/200) | **467,830** | **2.14** |
| `small-traffic-violation` | `toolkit-interpreter` (`1.3.0`) | INTERPRETER | PASSED (200/200) | 48,261 | 20.72 |
| `small-traffic-violation` | `apache-kie-10.2.0` | INTERPRETER | PASSED (200/200) | 10,069 | 99.32 |
| `small-traffic-violation` | `goldmansachs-jdmn-10.2.0` | INTERPRETER | PASSED (200/200) | 2,479 | 403.37 |
| `small-traffic-violation` | `finos-fluxnova-3.1.1` | INTERPRETER | PASSED (200/200) | 1,936 | 516.59 |
| `medium-abigone` | `toolkit-generated-java` (`1.3.0`) | COMPILER | PASSED (200/200) | **280,656** | **3.56** |
| `medium-abigone` | `toolkit-interpreter` (`1.3.0`) | INTERPRETER | PASSED (200/200) | 33,377 | 29.96 |
| `medium-abigone` | `apache-kie-10.2.0` | INTERPRETER | PASSED (200/200) | 5,882 | 170.00 |
| `medium-abigone` | `goldmansachs-jdmn-10.2.0` | INTERPRETER | PASSED (200/200) | 1,287 | 777.19 |
| `medium-abigone` | `finos-fluxnova-3.1.1` | INTERPRETER | `UNSUPPORTED_CONSTRUCT` (DMN-02003) | — | — |
| `big-ch11-loan-origination` | `toolkit-generated-java` (`1.3.0`) | COMPILER | PASSED (200/200) | **12,349** | **80.98** |
| `big-ch11-loan-origination` | `toolkit-interpreter` (`1.3.0`) | INTERPRETER | PASSED (200/200) | 11,972 | 83.53 |
| `big-ch11-loan-origination` | `apache-kie-10.2.0` | INTERPRETER | PASSED (200/200) | 1,833 | 545.61 |
| `big-ch11-loan-origination` | `goldmansachs-jdmn-10.2.0` | INTERPRETER | `MISMATCH` (`Applicant data` parser error -> `null`) | — | — |
| `big-ch11-loan-origination` | `finos-fluxnova-3.1.1` | INTERPRETER | `UNSUPPORTED_CONSTRUCT` (DMN-02004, BKMs) | — | — |
