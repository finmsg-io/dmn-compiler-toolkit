# Backend Capability and Parity Matrix

Status: implementation-aligned reference. Reviewed: 2026-12-25 (`v1.7.0`, pinned TCK `83608b156ec261462f55d9826ea11bc44f3d9c7d`, 3,439 cases).
This page describes representations, verified behavior and capability boundaries;
it does not turn aggregate TCK results into guarantees for every possible model.

## Execution and reflection boundaries

| Component | Execution | Reflection and fallback boundary |
| --- | --- | --- |
| Interpreter (`dmn-runtime`) | JVM Runtime IR evaluation with lexical frames | Model-defined Java descriptors use the explicit, default-deny `ExternalJavaPolicy`. |
| Java generator (`dmn-generator-java`) | Direct or portable DMNIR Java source compiled to a JVM engine | Comparator calls use generated `FeelCallable` or the two-argument BKM adapter. External Java calls retain the runtime policy boundary. |
| Standalone Rust & WebAssembly generator (`dmn-generator-rust`) | Native Rust crate (`pub mod typed`, `pub mod arrow_ffi`) or `wasm32-unknown-unknown` `.wasm` (`--target wasm`, `pub mod wasm_abi`) generated from `.dmnir` | Zero JVM dependency, zero external Cargo crates, zero DMN XML or FEEL parsing at runtime; deterministic decimal/temporal runtime. Dynamic `evaluate(&BTreeMap)` API is verified on all `3,439` TCK cases; `typed`, `arrow_ffi`, and `wasm_abi` carry dedicated parity tests (`tests/wasm_abi.rs` across strings, nulls, decimals, nested records, and lists + Playwright Chromium E2E) rather than a full 3,439-case JSON-ABI sweep. |
| Generic & Typed gRPC (`dmn-grpc`) | Generated Java engines served over real Netty HTTP/2 Protobuf RPCs (plus optional GraalVM Native Image sidecar) | Generic `Evaluate` API and model-specific typed Protobuf/gRPC services share the generated Java engine and policy boundary. |
| Spark generator (`dmn-generator-sparksql`) | Native CTE queries with optional decision-level JVM fallback | Routing is chosen before execution. Native temporal SQL uses Spark `try_reflect` with generator-selected JDK factories; permitted model-selected literal Java calls have a separate policy check. |
| Flink SQL generator (`dmn-generator-flinksql`) | Pure-CTE Apache Flink `2.3.1` Table API / SQL queries for bounded batch and append-only streaming enrichment, with optional lossless `FlinkSqlDecisionFunction` / `FlinkSqlModelFunction` | Verified on `3,439 / 3,439` native TCK cases (`-Ptck-flink`, `0` fallback) and 3-tier pure-CTE throughput benchmarks (`HashEx=0`); requires explicit `-Ptck-flink` selection (gated in `publish-release.yml`). |
| Apache Kafka Streams `4.x` (`dmn-integration-kafka-streams`) | In-process `FixedKeyProcessor` topology integration (`DmnKafkaStreamsTopology`, `DmnKafkaStreamsEvaluator`) executing `DmnRuntime` (with optional `evaluateWithTrace`) or Generated Java (`forFunction`) | Verified on `3,439 / 3,439` official TCK cases (`-Ptck,tck-kafka`, gated in `publish-release.yml`), 16-thread concurrency, and Testcontainers KRaft broker IT. Ships built-in Lossless JSON, Protobuf, and Avro (`logicalType: decimal`) codecs (`kafka-streams` and `avro` `provided`; zero `dmn-compiler` compile deps) with `dmn.outcome/1` envelopes, headers, and `DmnTombstonePolicy`. |
| Microsoft KQL generator (`dmn-generator-kql`) | Pure zero-UDF Kusto Query Language tabular pipelines (`AllDecisions.kql`) and `.create-or-alter function` DDL (`CreateFunction.kql`) for Azure Data Explorer, Microsoft Fabric RTI, and Microsoft Sentinel | Zero Azure SDK compile dependencies; exact 128-bit `decimal(...)` literals; FEEL 3VL null logic; `3,439 / 3,439` (`100.00%`) native pure KQL lowering (`-Ptck,tck-kql`, `0` fallback); live Docker Kustainer execution parity vs `DmnRuntime` in CI; `DmnTargetPreflight` `"kql"` profile flags external Java / recursive BKMs. |
| DuckDB SQL generator (`dmn-generator-duckdb`) | Pure zero-UDF DuckDB SQL topologically chained CTEs (`AllDecisions.sql`) and `CREATE OR REPLACE VIEW` DDL (`DecisionsView.sql`) for local Parquet/JSONL batch replay and embedded analytics | Zero compile-time DuckDB dependencies (`duckdb_jdbc` test-scoped); exact `DECIMAL` arithmetic, `SqlRangeTreeOptimizer` binary trees, and FEEL 3VL null logic; `3,439 / 3,439` (`100.00%`) native pure DuckDB SQL lowering and live embedded `jdbc:duckdb:` execution parity (`-Ptck,tck-duckdb`, `0` fallback, `0` skipped). |
| Optimizer (`dmn-optimizer`) | Compile-time IR transformations, not a separate execution backend | Bounded folding and simplification; backend conformance is measured after optimization. |

Module responsibilities are described in the [module catalog](../modules.md).
Generated comparator dispatch (`HARD-03`) is distinct from policy-controlled host
reflection (`ExternalJavaPolicy`, verified under 16-thread isolation in
`DmnRuntimeAndBackendConcurrencyTest`). No blanket reflection-free runtime claim is made.

## FEEL values and transport

The interpreter and generated Java use JVM FEEL values. Spark schemas depend on
the chosen plan: an ordinary column mapping is not a promise of lossless FEEL
transport. Use the generated input schema, matching codec projections and result
decoding described in the [Apache Spark SQL Developer Guide](../guides/spark-sql-developer-guide.md).

| FEEL value | Interpreter / generated Java | Spark representation and boundary |
| --- | --- | --- |
| String / boolean | `String`, nullable `Boolean` | Native string/boolean columns; null behavior is operator-specific. |
| Number | `BigDecimal`; arithmetic uses the runtime's defined precision rules | Ordinary NUMBER maps to DOUBLE. Verified exact plans add lossless projections and encoded results; a rounded external DOUBLE cannot recover its original decimal. |
| Date | `LocalDate` | Ordinary schema mapping has DATE, while lossless hybrid transport uses encoded FEEL values and eligible native projections. |
| Time | `LocalTime` or `OffsetTime` | Encoded values preserve nanoseconds/offsets; eligible native SQL operates on generated projections. A bare timestamp is not the lossless contract. |
| Date and time | `LocalDateTime`, `OffsetDateTime` or `ZonedDateTime` | Encoded values and eligible temporal projections retain precision, offsets and named zones. Support depends on the lowering proof. |
| Year/month duration | `Period` | Encoded FEEL values preserve duration kind, including zero. Do not assume every plan exports a Spark interval. |
| Day/time duration | `Duration` | Encoded FEEL values preserve duration kind and nanoseconds; native arithmetic is admitted by capability checks. |
| List | JVM lists, including mixed values and null members | Arrays when element layouts are native; encoded payloads for other shapes. Native eligibility depends on source and result types. |
| Context | Name/value maps | Structs for verified native field layouts; encoded payloads otherwise. Missing fields, nulls and field ordering need their applicable lowering checks. |
| Function | Runtime/generated closures and lexical bindings | Functions are not exported as Spark values. Statically resolved bounded consumers can lower to native SQL; unsupported subgraphs retain fallback. |

Implementation references: `SparkSqlSchemaGenerator.mapType`,
`SparkSqlFeelValueCodec`, `SparkSqlFallbackTransport`, `SparkSqlExactArithmeticInput`,
and the individual native lowering proofs.

## Decision tables and error behavior

| Feature | Verified behavior | Scope / boundary |
| --- | --- | --- |
| UNIQUE, FIRST, PRIORITY, ANY | The pinned official cases pass for the recorded backends. | Matching, priority and output equality follow each policy; no blanket guarantee for untested type combinations. |
| COLLECT, SUM, MIN, MAX, COUNT | Covered by official decision-table cases and executing integration tests. | Native Spark aggregation still requires supported result/input representations. |
| RULE ORDER / OUTPUT ORDER | Recorded official cases preserve required ordering. | Nested or unsupported output shapes require their own capability checks. |
| Invalid arithmetic / coercion | Applicable FEEL error/null results are checked against expected values. | Type-proven invalid expressions can produce executable null plans; structural compilation errors still fail preparation. |
| Predicates, filters, quantifiers | Operator-specific null/error behavior, scalar/list handling and short-circuiting are exercised. | SQL null logic alone does not establish FEEL semantics; invalid nonboolean predicates must retain the runtime behavior. |
| Missing outputs / compilation blocks | Missing requested outputs fail; compilation rejection cannot pass as a negative test. | Every official case must execute and match its requested results. |
| Host policy denial / SQL failure | Denial and unexpected execution failures remain failures. | Native errors and null results do not trigger a fallback retry. |

The executing suites include `OfficialTckSuiteTest`, `SparkSqlDmnIntegrationTest`,
`SparkSqlHybridIntegrationTest`, `DmnRuntimeAndBackendConcurrencyTest`, and
generated-Java parity/comparator regressions.

## Conformance evidence

The [public TCK record](../tck-conformance.md) owns current figures and provenance (pinned TCK revision `83608b156ec261462f55d9826ea11bc44f3d9c7d`, **3,439 cases**):

- **All 11 backends pass 3,439 / 3,439 (100.00%)** (`37,829 / 37,829` total outcomes, `0` failures, `0` errors):
  - Standalone Rust (`dmnir -> rust`, dynamic API): **3,439 / 3,439 (100.00%)**
  - Portable DMNIR Java (`dmnir -> java`): **3,439 / 3,439 (100.00%)** (`73.31 s`)
  - Java Interpreter (`optimized-interpreter`): **3,439 / 3,439 (100.00%)** (`28.57 s`)
  - Direct Generated Java (`optimized-generated-java`): **3,439 / 3,439 (100.00%)** (`67.25 s`)
  - Optimized Spark SQL (`optimized-generated-sparksql-hybrid`): **3,439 / 3,439 native (100.00%)** (**0 fallback**, `0` compilation blocks, `0` unknown routes, `370.0 s`)
  - Optimized Apache Flink SQL (`optimized-generated-flinksql-hybrid`): **3,439 / 3,439 native (100.00%)** (**0 fallback**, gated in `publish-release.yml`)
  - Generic gRPC (`optimized-generated-grpc`): **3,439 / 3,439 (100.00%)** (`3,439` RPCs, `101.2 s`)
  - Typed gRPC (`optimized-generated-typed-grpc`): **3,439 / 3,439 (100.00%)** (`3,542` RPCs, `0` unsupported, `905.6 s`)
  - Apache Kafka Streams `4.x` (`-Ptck,tck-kafka` / `KafkaStreamsTckExecutionTest`): **3,439 / 3,439 (100.00%)** (`20.15 s`, lossless JSON + `dmn.outcome/1` envelope & headers, gated in `publish-release.yml`)
  - Microsoft KQL (`dmn-generator-kql`, `-Ptck,tck-kql` / `KqlTckExecutionTest`): **3,439 / 3,439 native pure KQL lowering (100.00%)** (**0 fallback**, `33.92 s`) + live Docker Kustainer execution parity vs `DmnRuntime` (`DmnKqlKustainerParityTest` in `Maven CI`)
  - DuckDB SQL (`dmn-generator-duckdb`, `-Ptck,tck-duckdb` / `DuckDbTckExecutionTest`): **3,439 / 3,439 native pure DuckDB SQL lowering (100.00%)** (**0 fallback**, `21.81 s`) + live embedded `jdbc:duckdb:` execution parity & `read_json_auto` JSONL replay (`DmnDuckDbGeneratorTest`)
- [Retained Spark native ledger](../assets/tck-accounting-sparksql-native.json): pinned TCK revision `83608b156ec261462f55d9826ea11bc44f3d9c7d` (`3,439` cases), Spark `4.2.0` and JDK `25`.

This establishes self-verified conformance for that pinned inventory. Databricks,
Photon, streaming deployments, arbitrary model combinations and performance need
separate evidence. Generator regression SQL-action rates have a different
denominator from official TCK case counts.
