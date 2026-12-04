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
