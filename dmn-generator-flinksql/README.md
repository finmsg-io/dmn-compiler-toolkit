# DMN Generator Flink SQL (`dmn-generator-flinksql`)

Generates pure-CTE Apache Flink `2.3.1` SQL queries, Flink Table DDL, append-only streaming `INSERT INTO` enrichment jobs, and optional lossless hybrid `ScalarFunction` fallbacks directly from DMN Runtime IR.

- **100.00% OMG DMN TCK conformance (`3,437 / 3,437` native, `0` fallback, `0` UDFs)** verified via `-Ptck-flink` on official TCK revision `ce9dbb4fd378cd5e07f38282dd32ad253b22d940`.
- **Stateless per-row execution (`HashEx = 0`)** across Small, Medium, and Big (`OMG Ch. 11`) benchmark tiers in both bounded batch and append-only streaming modes.

For full walkthroughs, Kafka streaming enrichment examples, type mapping, and tuning guidance, see the [Apache Flink SQL Developer Guide](../docs/guides/flink-sql-developer-guide.md).

## Execution modes

- **Pure-CTE (`DmnFlinkSqlGeneratorOptions.pureCte(...)`)**: Emits topologically ordered `WITH cte_N AS (...)` SQL queries with `0` UDFs and exact `DECIMAL(38, 10)` arithmetic. Unsupported FEEL constructs throw `UnsupportedFlinkSqlException`.
- **Streaming Enrichment (`DmnFlinkSqlGeneratorOptions.streamingEnrichment(...)`)**: Extends Pure-CTE with passthrough metadata columns (e.g., `msg_id`, event timestamps), Flink `CREATE TABLE` DDL (`schemaDdlSql()`), and a ready-to-submit `INSERT INTO <sink> ...` job (`enrichmentJobSql()`).
- **Hybrid Lossless Fallback (`DmnFlinkSqlGeneratorOptions.hybrid(...)`)**: Statically routes supported decisions to native Flink SQL and unsupported subgraphs to registered `FlinkSqlDecisionFunction` (`ScalarFunction`) wrappers backed by `DmnRuntime` with default-deny `ExternalJavaPolicy.denyAll()`.

## Quick start

```java
DmnCompilationResult compiled = new DmnCompiler().compile(
        source, resolver, DmnCompilerOptions.optimized());

Map<Integer, String> slotNames = new LinkedHashMap<>();
var model = compiled.compiledModel().orElseThrow();
model.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
model.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

DmnFlinkSqlGeneratorOptions opts = DmnFlinkSqlGeneratorOptions.streamingEnrichment(
        "orders_in", "orders_out", List.of("msg_id"), slotNames);
DmnFlinkSqlGeneratorResult generated = new DmnFlinkSqlGenerator()
        .generate(compiled.optimizedRuntimeModel().orElseThrow(), opts);

// Inspect generated SQL artifacts
String allDecisionsSql = generated.allDecisionsSql();
String ddlSql = generated.schemaDdlSql();
String jobSql = generated.enrichmentJobSql();
```

## Verification & benchmarks

```bash
# Unit & integration tests (batch, streaming, hybrid fallback)
mvn -pl dmn-generator-flinksql test

# 3-tier Pure-CTE throughput & physical-plan benchmark (persistent MiniCluster, 0 UDFs)
mvn -pl dmn-generator-flinksql -Dtest=FlinkSqlPureCteBatchThroughputTest \
    -Dflink.bench.full=true -Dflink.bench.parallelism=1,4 test

# Full 3,437-case official OMG DMN TCK verification
mvn -Ptck -Ptck-flink -pl dmn-tck-runner -Dtest=OfficialTckSuiteTest test
```

## Documentation

- [Apache Flink SQL Developer Guide](../docs/guides/flink-sql-developer-guide.md)
- [Performance & Benchmarks Guide](../docs/guides/performance-and-benchmarks.md)
- [TCK Conformance Record](../docs/tck-conformance.md)
- [Module TODO & Backlog](../docs/todos/dmn-generator-flinksql.md)
