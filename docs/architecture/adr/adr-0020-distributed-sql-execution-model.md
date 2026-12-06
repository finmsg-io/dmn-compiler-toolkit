# ADR-0020 — Distributed SQL Execution Model (Pure-CTE Lowering for Spark & Flink)

| Field | Value |
| --- | --- |
| Status | Accepted |
| Decision | ADR-0020 |
| Date | 2026-12-06 |
| Modules | `dmn-generator-sparksql` (implemented), `dmn-generator-flinksql` (`R15-04a`, planned) |

## Context

Enterprise data pipelines on Apache Spark and Apache Flink need to evaluate DMN decision models at lakehouse and streaming scale without paying per-row JVM/Python UDF serialization overhead or maintaining hand-translated SQL rules that drift from the authoritative DMN source.

## Decision

1. **Pure-CTE SQL lowering from Runtime IR:** Compile DMN decision graphs into topologically ordered SQL Common Table Expressions (`WITH cte_0 AS (...), cte_1 AS (...) SELECT ...`) so distributed query optimizers (such as Spark Catalyst Whole-Stage CodeGen) can fuse, vectorize, and execute decisions natively with **zero UDF overhead**.
2. **Static capability routing with fail-closed boundaries:** Analyze every decision subgraph before execution (`SparkSqlCapabilityAnalyzer`). Native SQL errors and legitimate FEEL `null` values never trigger silent runtime retries into a Java fallback UDF.
3. **Explicit lossless FEEL value transport:** Because ordinary SQL `DOUBLE` columns cannot preserve arbitrary 34-digit IEEE-754 `DECIMAL128` precision or full FEEL temporal offsets/durations, exact native plans and opt-in hybrid fallback use generated schema projections and lossless FEEL value codecs (`SparkSqlFeelValueCodec`, `SparkSqlFallbackTransport`).
4. **100% official OMG DMN TCK bar:** Any distributed SQL backend claiming full DMN conformance must verify all `3,437 / 3,437` pinned official CL2/CL3 TCK cases (as achieved natively with `0` fallback by `dmn-generator-sparksql` on Spark `4.2.0`, and set as the mandatory target for Apache Flink SQL in `R15-04a`).

## Alternatives Considered

- **Scala/Python UDF wrapping `DmnInterpreter`:** Simple to wire, but serializes every row out of columnar engine memory into JVM/Python objects, destroying throughput and preventing Catalyst/Flink SQL optimization.
- **SQL-only subset without lossless transport:** Faster to implement, but silently loses `DECIMAL128` precision and temporal fidelity on complex financial DMN models.

## Consequences

- **Positive:** `dmn-generator-sparksql` achieves `3,437 / 3,437` (`100.00%`) native TCK passes (`0` fallback) and `946k` Small / `358k` Medium / `52k` Big rows/s on the measured 4-core host with zero UDFs.
- **Negative / Trade-offs:** Exact FEEL semantics (three-valued logic, temporal offsets, decimal scale) require substantial static lowering proofs and engine-specific SQL dialect handling.

## References

- [ADR-0010 — Multi-backend architecture](adr-0010-multi-backend-architecture.md)
- [Spark SQL Architecture & Impedance Mismatch](../../sparksql-architecture.md)
- [Backend Capability and Parity Matrix](../backend-parity-matrix.md)
- [TCK Conformance Record](../../tck-conformance.md)
