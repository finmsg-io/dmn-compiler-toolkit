# `dmn-generator-flinksql` TODO

<!-- generated-toc:start -->
## Table of contents

- [Current status](#contents-section-1)
- [Next planned work](#contents-section-2)
<!-- generated-toc:end -->

Last reviewed: 2026-12-08

The `dmn-generator-flinksql` module owns pure-CTE Apache Flink `2.3.1` SQL generation for bounded batch and append-only streaming message enrichment, plus an opt-in lossless `FlinkSqlDecisionFunction` / `FlinkSqlModelFunction` hybrid fallback. See the [Apache Flink SQL Developer Guide](../guides/flink-sql-developer-guide.md) and [Performance & Benchmarks](../guides/performance-and-benchmarks.md).

<a id="contents-section-1"></a>
## Current status

| Priority | Work item | Status | Evidence |
| --- | --- | --- | --- |
| `R15-04a` | Pure-CTE Flink SQL generator (`DmnFlinkSqlGenerator`, `FlinkSqlExpressionEmitter`, `FlinkSqlTypeMapper`, `FlinkSqlConstantFolder`) | `done` | `DmnFlinkSqlGeneratorIntegrationTest` (3/3), `FlinkSqlRuntimeSmokeTest` (1/1) |
| `R15-04a` | Full official OMG DMN TCK compliance on Apache Flink `2.3.1` (`-Ptck-flink`) | `done` | **`3,437 / 3,437` (`100.00%`) native**, `0` fallback, `0` UDFs in `219.9 s` |
| `R15-13` | 3-tier Pure-CTE Flink SQL throughput & physical-plan benchmark (`FlinkSqlPureCteBatchThroughputTest`) | `done` | Persistent shared `MiniCluster`, unthrottled `datagen` → `blackhole`, `HashEx = 0` on all 3 tiers (`83.6k` S / `185.0k` M / `11.9k` Big rows/s at `1M` rows, `P=4`) |
| `R15-13` | Eliminate `big-ch11` `COLLECT SUM` hash-shuffle `Exchange`s via `FLATTEN` unwrapping in `tryEmitAlgebraicSum` | `done` | `HashEx` reduced from `2` → `0` on `big-ch11-loan-origination` |

<a id="contents-section-2"></a>
## Next planned work

- Profile `big-ch11` Janino-generated `Calc` code on Flink `2.3.1` to identify decimal/expression simplification opportunities (shared sub-expression hoisting and `DECIMAL` fast paths gated by `3,437/3,437` TCK parity).
- Add an end-to-end Kafka-connector streaming enrichment example under `examples/`.
