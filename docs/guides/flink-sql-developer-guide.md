# Apache Flink SQL Developer Guide (`dmn-generator-flinksql`)

Last reviewed: 2026-12-08

This guide is a hands-on developer manual for compiling DMN `1.3` / `1.5` / `1.6` XML and `.decision` DSL models into native **Apache Flink `2.3.1` SQL** using `io.finmsg.dmn:dmn-generator-flinksql`.

---

## 1. Overview & Architecture

`dmn-generator-flinksql` translates optimized DMN Runtime IR (`RuntimeOptimizedModel`) into stateless, topologically ordered Flink SQL Common Table Expressions (`WITH cte_0 AS (...), cte_1 AS (...), ...`):

```mermaid
flowchart LR
    SRC[".decision DSL or DMN XML"] --> COMP["DmnCompiler (optimized)"]
    COMP --> IR["RuntimeOptimizedModel"]
    IR --> GEN["DmnFlinkSqlGenerator"]
    GEN --> SQL["Pure-CTE SQL (0 UDFs)"]
    GEN --> DDL["SchemaDdl.sql & EnrichmentJob.sql"]
    GEN --> UDF["Optional Hybrid ScalarFunction"]
    SQL --> FLINK["Apache Flink 2.3.1 Table API / SQL (Batch & Streaming)"]
```

Key properties:

- **100.00% OMG DMN TCK compliance:** All **`3,439 / 3,439`** pinned official TCK cases execute natively on Apache Flink `2.3.1` (`0` fallback, `0` UDFs, verified in `-Ptck-flink`).
- **Stateless per-row execution:** Generated queries compile to fused `Calc` operators with **`0` hash-shuffle `Exchange`s** across Small, Medium (`abigone`), and Big (`OMG Ch. 11`) workloads, making them safe for both bounded batch and unbounded append-only streaming jobs.
- **Exact decimal precision:** FEEL `number` values default to `DECIMAL(38, 10)` (configurable via `DmnFlinkSqlGeneratorOptions`).
- **Default-deny security:** Model-defined external Java calls are denied by default via `ExternalJavaPolicy.denyAll()`.

---

## 2. Maven Dependencies

`dmn-generator-flinksql` declares `flink-table-api-java` as `provided` so your Flink cluster or application controls the Flink runtime classpath.

```xml
<dependencies>
    <dependency>
        <groupId>io.finmsg.dmn</groupId>
        <artifactId>dmn-compiler</artifactId>
        <version>1.5.2</version>
    </dependency>
    <dependency>
        <groupId>io.finmsg.dmn</groupId>
        <artifactId>dmn-generator-flinksql</artifactId>
        <version>1.5.2</version>
    </dependency>

    <!-- Provided by your Flink 2.3.1 cluster at runtime; add planner/runtime/clients for local execution -->
    <dependency>
        <groupId>org.apache.flink</groupId>
        <artifactId>flink-table-api-java</artifactId>
        <version>2.3.1</version>
    </dependency>
    <dependency>
        <groupId>org.apache.flink</groupId>
        <artifactId>flink-table-planner-loader</artifactId>
        <version>2.3.1</version>
        <scope>runtime</scope>
    </dependency>
    <dependency>
        <groupId>org.apache.flink</groupId>
        <artifactId>flink-table-runtime</artifactId>
        <version>2.3.1</version>
        <scope>runtime</scope>
    </dependency>
</dependencies>
```

**Requirements:** JDK 25+ and Apache Flink `2.3.1`.

---

## 3. Execution Modes & Core API

### 3.1 Mode 1 — Pure-CTE Batch or Streaming Query (`pureCte`)

Use `DmnFlinkSqlGeneratorOptions.pureCte(inputTableName, customSlotNames)` when you want 100% native Flink SQL with zero UDF registration.

```java
import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.generator.flinksql.*;
import org.apache.flink.table.api.*;
import org.apache.flink.types.Row;
import java.nio.file.*;
import java.util.*;

Path modelPath = Path.of("examples/pattern-catalog/tiered-fee-schedule.decision");
DmnSource source = new DmnSource(
        DmnSourceId.of(modelPath.toUri().toString()),
        Files.readAllBytes(modelPath));

DmnCompilationResult compiled = new DmnCompiler().compile(
        source,
        new FilesystemDmnModelResolver(modelPath.getParent()),
        DmnCompilerOptions.optimized());

if (compiled.hasErrors()) {
    throw new IllegalStateException("Compilation failed: " + compiled.diagnostics());
}

// Map IR value slots to readable SQL column names
DmnCompiledModel model = compiled.compiledModel().orElseThrow();
Map<Integer, String> slotNames = new LinkedHashMap<>();
model.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
model.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

DmnFlinkSqlGeneratorResult generated = new DmnFlinkSqlGenerator().generate(
        compiled.optimizedRuntimeModel().orElseThrow(),
        DmnFlinkSqlGeneratorOptions.pureCte("orders_in", slotNames));

assert generated.allNative();
assert generated.functions().isEmpty();

// Access per-decision SQL or all-decisions SQL
String allSql = generated.allDecisionsSql();
int feeSlot = model.decisionSlots().get("FinalFee");
String singleDecisionSql = generated.sqlFiles().get("Decision_" + feeSlot + ".sql");
```

### 3.2 Mode 2 — Append-Only Streaming Enrichment (`streamingEnrichment`)

For Kafka / event-stream enrichment where correlation keys (such as `msg_id`, `event_time`, `tenant_id`) must pass through untouched from source to sink, use `streamingEnrichment(...)`:

```java
DmnFlinkSqlGeneratorOptions opts = DmnFlinkSqlGeneratorOptions.streamingEnrichment(
        "payments_in",
        "payments_enriched_out",
        List.of("msg_id", "event_time"),
        slotNames);

DmnFlinkSqlGeneratorResult generated = new DmnFlinkSqlGenerator()
        .generate(compiled.optimizedRuntimeModel().orElseThrow(), opts);

// 1. Starter DDL with all input/output/passthrough columns
String ddlSql = generated.schemaDdlSql();

// 2. Ready-to-execute INSERT INTO `payments_enriched_out` WITH cte_0 AS (...) SELECT ...
String enrichmentJobSql = generated.enrichmentJobSql();

// Submit to a streaming TableEnvironment
TableEnvironment env = TableEnvironment.create(EnvironmentSettings.inStreamingMode());
// Register your Kafka/filesystem source & sink tables for `payments_in` and `payments_enriched_out`
env.executeSql(enrichmentJobSql);
```

### 3.3 Mode 3 — Focused Sub-DAG Query (`generateSubsetQuery`)

When a model defines many decisions but a pipeline only needs one or two outputs, emit only the transitive dependency closure:

```java
int targetDecisionId = compiled.optimizedRuntimeModel().orElseThrow()
        .model().decisions().stream()
        .filter(d -> d.resultSlot() == model.decisionSlots().get("Routing"))
        .findFirst().orElseThrow().id();

String focusedSql = new DmnFlinkSqlGenerator().generateSubsetQuery(
        compiled.optimizedRuntimeModel().orElseThrow(),
        DmnFlinkSqlGeneratorOptions.pureCte("ch11_batch_input", slotNames),
        Set.of(targetDecisionId));
```

### 3.4 Mode 4 — Hybrid Lossless Fallback (`hybrid`)

If a model contains dynamic FEEL constructs that cannot be lowered to pure SQL, enable `hybrid(...)`. Supported decisions remain pure SQL, while unsupported subgraphs route to a lossless `FlinkSqlDecisionFunction` (`ScalarFunction`) executing `DmnRuntime`:

```java
DmnFlinkSqlGeneratorResult generated = new DmnFlinkSqlGenerator().generate(
        compiled.optimizedRuntimeModel().orElseThrow(),
        DmnFlinkSqlGeneratorOptions.hybrid("loop_in", slotNames, ExternalJavaPolicy.denyAll()));

TableEnvironment env = TableEnvironment.create(EnvironmentSettings.inBatchMode());
generated.registerFunctions(env);

// Encode slot inputs into the `__dmn_feel_inputs` column using FlinkSqlFeelValueCodec
String payload = FlinkSqlFeelValueCodec.encodeSlotMap(Map.of(nSlot, new BigDecimal("5")));
```

Decode returned fallback column values with `FlinkSqlFeelValueCodec.decodeValue(encodedString)`.

---

## 4. Type Mapping (`FlinkSqlTypeMapper`)

| DMN / FEEL Type | Generated Flink SQL Type | Notes |
| --- | --- | --- |
| `number` | `DECIMAL(38, 10)` | Precision/scale configurable via `DmnFlinkSqlGeneratorOptions` |
| `string` | `STRING` | Backtick-quoted identifiers; UTF-8 safe |
| `boolean` | `BOOLEAN` | Three-valued FEEL logic preserved |
| `date` | `DATE` | ISO-8601 `LocalDate` |
| `time` | `STRING` / `TIME` | Preserves timezone offsets when needed |
| `date and time` | `STRING` / `TIMESTAMP` | Preserves offset/zone semantics |
| `duration` | `STRING` / `DECIMAL` | Years-months and days-time FEEL durations |
| `list<T>` | `ARRAY<T>` | Native Flink array operations |
| `context` / Record | `ROW<`field1` T1, ...>` | Nested `ROW<...>` structs supported |

Example nested `ROW` schema in Flink SQL:

```sql
CREATE TABLE borrowers (
  `Borrower` ROW<
    `CreditScore` DECIMAL(38, 10),
    `DebtToIncomeRatio` DECIMAL(38, 10),
    `EmploymentYears` DECIMAL(38, 10),
    `Delinquencies` DECIMAL(38, 10)
  >
) WITH (...);
```

---

## 5. Performance Tuning & Benchmarking

### 5.1 Production & Local Cluster Settings

- **Use a persistent Flink cluster (or shared `MiniCluster` in tests):** Calling `TableEnvironment.create(...)` with no remote target spins up an ephemeral `MiniCluster` per `executeSql().await()` (~4 s/job). Connect to a running Session Cluster (or shared `MiniCluster`) via:

  ```java
  Configuration cfg = new Configuration();
  cfg.setString("execution.target", "remote");
  cfg.setString("rest.address", "127.0.0.1");
  cfg.set(RestOptions.PORT, restPort);
  cfg.setString("table.exec.resource.default-parallelism", "4");
  cfg.setString("pipeline.object-reuse", "true");
  ```

- **Verify zero hash shuffles in the physical plan:** Call `env.explainSql(insertSql)` in CI to confirm `Exchange(distribution=[hash` does not appear for per-row decision workloads.
- **Unthrottle `datagen` in synthetic benchmarks:** Flink's `datagen` connector defaults to `'rows-per-second' = '10000'` even in batch mode; set `'rows-per-second' = '100000000'` when measuring throughput.

### 5.2 Running the Built-In 3-Tier Benchmark

```bash
# Default CI smoke scale (10,000 rows, P=4)
mvn -pl dmn-generator-flinksql -Dtest=FlinkSqlPureCteBatchThroughputTest test

# Full scale (100,000 & 1,000,000 rows, parallelism sweep, physical plan dump)
mvn -pl dmn-generator-flinksql -Dtest=FlinkSqlPureCteBatchThroughputTest \
    -Dflink.bench.full=true \
    -Dflink.bench.parallelism=1,4 \
    -Dflink.bench.mode=batch \
    -Dflink.bench.explain=false test
```

See the [Performance & Benchmarks Guide](performance-and-benchmarks.md) for measured 1M-row Flink `2.3.1` throughput numbers (`83.6k` Small / `185.0k` Medium / `11.9k` Big rows/s at `P=4`, `HashEx = 0`, `0` UDFs).

---

## 6. Official TCK Verification

Run all `3,439` pinned official OMG DMN TCK cases through `dmn-generator-flinksql`:

```bash
mvn -Ptck -Ptck-flink -pl dmn-tck-runner -Dtest=OfficialTckSuiteTest test
```

---

## 7. Operational Limits & Troubleshooting

- **Decimal overflow (`DECIMAL(38, 10)`):** If a model requires more than 28 integer digits or more than 10 fractional digits, pass custom `decimalPrecision` / `decimalScale` in `DmnFlinkSqlGeneratorOptions`.
- **External Java BKMs:** Denied by default (`ExternalJavaPolicy.denyAll()`). To allowlist specific static methods, pass an explicit `ExternalJavaPolicy` to `DmnFlinkSqlGeneratorOptions` and ensure the target classes are on the Flink TaskManager classpath.
- **Function values as top-level outputs:** DMN decisions returning first-class function values cannot be emitted as Flink SQL table columns; evaluate the consuming decision instead.
- **Runnable append-only streaming example (`examples/flink-streaming-enrichment/`):** Demonstrates deterministic streaming enrichment, null-safe input handling, malformed input quarantining, and an explicit `model_version` pass-through boundary (`FlinkStreamingEnrichmentExampleTest`).
- **See also:**
  - [Java Developer Guide](developer-guide.md)
  - [Performance & Benchmarks Guide](performance-and-benchmarks.md)
  - [Apache Spark SQL Developer Guide](spark-sql-developer-guide.md)
  - [TCK Conformance Record](../tck-conformance.md)
