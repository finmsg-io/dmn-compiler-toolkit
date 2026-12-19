# Apache Spark SQL Developer Guide (`dmn-generator-sparksql`)

Last reviewed: 2026-12-19 (`v1.6.0`)

This guide is a hands-on developer manual for compiling DMN `1.3` / `1.5` / `1.6` XML and `.decision` DSL models into pure-CTE **Apache Spark `4.2.0` SQL** (Catalyst & Databricks Photon compatible) using `io.finmsg.dmn:dmn-generator-sparksql`.

For deep architectural details on native capability proofs, routing boundaries, and exact-precision projections, see [Spark SQL Architecture](../sparksql-architecture.md).

---

## 1. Overview & Architecture

`dmn-generator-sparksql` lowers optimized DMN Runtime IR (`RuntimeOptimizedModel`) into stateless, topologically ordered Spark SQL Common Table Expressions (`WITH cte_0 AS (...), cte_1 AS (...), ...`) with **zero Python/JVM UDF overhead** on native routes:

```mermaid
flowchart LR
    SRC[".decision DSL or DMN XML"] --> COMP["DmnCompiler (optimized)"]
    COMP --> IR["RuntimeOptimizedModel"]
    IR --> GEN["DmnSparkSqlGenerator"]
    GEN --> SQL["Pure-CTE SQL (0 UDFs)"]
    GEN --> SCHEMA["Spark StructType Input Schema"]
    GEN --> UDF["Optional Hybrid Fallback UDF"]
    SQL --> SPARK["Apache Spark 4.2.0 / Databricks Photon (Batch & Structured Streaming)"]
```

Key properties:

- **100.00% OMG DMN TCK compliance:** Executes the official OMG DMN TCK natively on Apache Spark `4.2.0` with **`0` fallback** and **`0` UDFs** (verified via `-Ptck-spark`).
- **Batch & Structured Streaming:** Pure-CTE queries run unchanged on both bounded Spark DataFrames and Spark Structured Streaming (`SparkSqlMultiTableBatchAndStreamingIntegrationTest`).
- **Catalyst & Photon friendly:** Emits standard ANSI/Spark SQL expressions (`CASE`, `COALESCE`, `STRUCT`, `TRANSFORM`, `FILTER`, `AGGREGATE`, `FLATTEN`) so Catalyst whole-stage codegen and Databricks Photon vectorize execution natively.
- **Explicit hybrid fallback option:** When `hybrid` mode is enabled, unsupported custom subgraphs route deterministically before execution to an exact-value `SparkSqlDecisionUdf` (`SparkSqlFeelValueCodec`) with default-deny `ExternalJavaPolicy.denyAll()`.

---

## 2. Maven Dependencies

`dmn-generator-sparksql` declares `spark-sql_2.13` as `provided` so your Spark cluster or Databricks runtime controls the Spark classpath.

```xml
<dependencies>
    <dependency>
        <groupId>io.finmsg.dmn</groupId>
        <artifactId>dmn-compiler</artifactId>
        <version>1.6.0</version>
    </dependency>
    <dependency>
        <groupId>io.finmsg.dmn</groupId>
        <artifactId>dmn-generator-sparksql</artifactId>
        <version>1.6.0</version>
    </dependency>

    <!-- Provided by your Spark 4.2.0 cluster / Databricks runtime -->
    <dependency>
        <groupId>org.apache.spark</groupId>
        <artifactId>spark-sql_2.13</artifactId>
        <version>4.2.0</version>
        <scope>provided</scope>
    </dependency>
</dependencies>
```

---

## 3. Compiling a DMN Model to Pure-CTE Spark SQL

Compile any `.decision` or `.dmn` file with `DmnCompiler`, build a slot-name map, and invoke `DmnSparkSqlGenerator`:

```java
DmnCompilationResult compiled = new DmnCompiler().compile(
        source,
        new FilesystemDmnModelResolver(modelPath.getParent()),
        DmnCompilerOptions.optimized());

RuntimeOptimizedModel optimized = compiled.optimizedRuntimeModel().orElseThrow();
Map<Integer, String> slotNames = new LinkedHashMap<>();
compiled.compiledModel().orElseThrow().inputSlots()
        .forEach((name, slot) -> slotNames.put(slot, name));
compiled.compiledModel().orElseThrow().decisionSlots()
        .forEach((name, slot) -> slotNames.put(slot, name));

DmnSparkSqlGeneratorResult result = new DmnSparkSqlGenerator().generate(
        optimized,
        DmnSparkSqlGeneratorOptions.of("payments_input", /* hybridFallback = */ false, slotNames)
                .withExternalJavaPolicy(ExternalJavaPolicy.denyAll()));

// Inspect generated SQL and Spark input StructType
StructType inputSchema = result.inputSchema();
String sql = result.sqlQueries().get("ReleaseAction.sql");
```

### Executing Against a Spark `Dataset<Row>`

Register your input DataFrame as the configured temporary view (`payments_input`) and run the generated SQL directly through `SparkSession`:

```java
inputDf.createOrReplaceTempView("payments_input");

// Only needed when hybridFallback = true and a decision uses fallback
result.registerUdfs(spark);

Dataset<Row> enriched = spark.sql(sql);
enriched.show(false);
```

### Executing in Spark Structured Streaming

Because generated CTE queries are purely row-stateless projections, register a streaming DataFrame as a temporary view and execute the same SQL query:

```java
Dataset<Row> rawStream = spark.readStream()
        .format("kafka")
        .option("kafka.bootstrap.servers", "localhost:9092")
        .option("subscribe", "payments.in")
        .load()
        .select(functions.from_json(functions.col("value").cast("string"), inputSchema).alias("p"))
        .select("p.*");

rawStream.createOrReplaceTempView("payments_input");
Dataset<Row> decisionStream = spark.sql(sql);
```

---

## 4. Precision, Hybrid Mode & Capability Diagnostics

- **Exact `BigDecimal` handling:** Standard Spark `DOUBLE` columns do not preserve arbitrary FEEL `BigDecimal` precision. For financial or high-precision numeric models, inspect the generated schema (`result.inputSchema()`), use exact `DECIMAL` columns where supported, and validate boundary cases against `DmnRuntime` (see [Spark SQL Architecture](../sparksql-architecture.md) for `SparkSqlFeelValueCodec` and exact-projection details).
- **Strict native mode (`hybridFallback = false`):** Rejects any unsupported subgraph at compile time with `UnsupportedRelationalSqlException` so no hidden UDFs ever enter production SQL plans.
- **Hybrid mode (`hybridFallback = true`):** Routes unsupported subgraphs statically before execution to `SparkSqlDecisionUdf` (preserving exact FEEL semantics); a native SQL runtime error never silently retries through the interpreter.
- **CLI preflight:** Run `dmnc build --profile` or VS Code `dmn.targetProfile` preflight checks before deploying models to Spark SQL.

---

## 5. Verification

Run the Spark SQL unit, multi-table batch, and Structured Streaming integration tests:

```bash
mvn -pl dmn-generator-sparksql -am test
```

Run the full official OMG DMN TCK against Spark SQL:

```bash
mvn -Ptck,tck-spark -pl dmn-tck-runner -am test
```
