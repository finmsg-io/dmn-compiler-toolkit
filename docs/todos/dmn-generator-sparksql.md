# `dmn-generator-sparksql` TODO

<!-- generated-toc:start -->
## Table of contents

- [Current status](#contents-section-1)
<!-- generated-toc:end -->

Last reviewed: 2026-12-06

The `dmn-generator-sparksql` module owns native Spark SQL CTE generation and an opt-in decision-level Java UDF bridge (`SparkSqlDecisionUdf`). See [Spark SQL architecture](../sparksql-architecture.md) for the lossless input/output contract and capability boundaries, and [TCK conformance](../tck-conformance.md) for the current `3,437 / 3,437` native Spark SQL checkpoint (`0` fallback).

<a id="contents-section-1"></a>
## Current status

| Priority | Work item | Status | Evidence |
| --- | --- | --- | --- |
| P11.1 | Lower FEEL expressions & decision tables into Spark SQL CTE expressions | `done` | `SparkSqlExpressionEmitter` |
| P11.2 | Generate Spark SQL `StructType` input/output schemas | `done` | `SparkSqlSchemaGenerator` |
| P11.3 | Generate CTE `<decision-name>.sql` files & `DmnSparkSqlRunner` Java wrapper | `done` | `DmnSparkSqlGenerator` |
| P11.4 | Integration test suite on local Spark Session (batch & streaming) | `done` | `SparkSqlDmnIntegrationTest`, `SparkSqlMultiTableBatchAndStreamingIntegrationTest` |
| P15.S | Upgrade Spark dependency to `4.2.0` | `done` | `pom.xml` `spark.version=4.2.0` |
| Hybrid 1–4 | Static subgraph routing, lossless FEEL codec, and native execution of all `3,437` official TCK cases | `done` | `3,437 / 3,437` native (`100.00%`, `0` fallback); see [TCK conformance](../tck-conformance.md) |
| HARD-02 | Consolidate SQL literal escaping and lock supported parser contract | `closed` (`R14-06`) | `SparkSqlLiterals.string`; default `spark.sql.parser.escapedStringLiterals=false` verified across all `3,437` native cases |
| Bench | Pure-CTE Spark SQL 3-tier throughput & parity benchmark | `done` | `946k` Small / `358k` Medium / `52k` Big rows/s (`0` UDFs, `600/600` parity); see [Performance & Benchmarks](../guides/performance-and-benchmarks.md) |
