# DuckDB SQL Developer Guide

**Outcome:** Compile DMN 1.3 / 1.5 / 1.6 XML or `.decision` models into pure, zero-UDF **DuckDB SQL** (`AllDecisions.sql` CTEs and `DecisionsView.sql` `CREATE OR REPLACE VIEW` DDL) for local batch classification, Parquet/JSONL policy replay, and version diffs — with zero Spark cluster or Docker overhead.

**Prerequisites:** JDK 25+ (for Java API / `dmnc`), or any DuckDB CLI / Python / JDBC environment to execute the generated `.sql` file at runtime (zero compiler or JVM needed at runtime).

---

## 1. Quickstart with `dmnc` CLI

Compile any `.decision` or `.dmn` model directly to native DuckDB SQL:

```bash
# Emit topologically chained DuckDB SQL CTEs
dmnc compile examples/sanctions-triage/sanctions-triage.decision \
  --target duckdb \
  --out target/sanctions-duckdb.sql

# Generate 100,000 deterministic JSONL test events
dmnc loadgen examples/sanctions-triage/sanctions-triage.decision \
  --target jsonl \
  --rows 100000 \
  --distribution boundary \
  --seed 42 \
  --out target/sanctions-events.jsonl
```

Replay directly in DuckDB over local JSONL or Parquet:

```sql
CREATE OR REPLACE VIEW input_events AS
SELECT * FROM read_json_auto('target/sanctions-events.jsonl');

-- Execute target/sanctions-duckdb.sql directly against input_events
```

---

## 2. Java API (`dmn-generator-duckdb`)

Add `dmn-generator-duckdb` to your build (`dmn-runtime-ir` + `dmn-runtime` only — zero compile-time DuckDB dependency):

```xml
<dependency>
    <groupId>io.finmsg.dmn</groupId>
    <artifactId>dmn-generator-duckdb</artifactId>
    <version>1.7.0</version>
</dependency>
```

Generate SQL and execute via embedded `jdbc:duckdb:`:

```java
DmnCompiledModel compiled = new DmnCompiler().compile(source).compiledModel().orElseThrow();
Map<Integer, String> slotNames = new LinkedHashMap<>();
compiled.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
compiled.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

DmnDuckDbGeneratorResult sql = new DmnDuckDbGenerator().generate(
        compiled.optimizedModel(),
        DmnDuckDbGeneratorOptions.of("read_json_auto('events.jsonl')", slotNames));

String query = sql.allDecisionsSql();  // Pure-CTE SELECT
String view  = sql.viewDdlSql();       // CREATE OR REPLACE VIEW
```

---

## 3. Optimizations & Semantics

- **Zero UDFs & Zero Runtime Compiler:** Generated SQL runs on standard DuckDB (`duckdb` CLI, Python `duckdb`, or `duckdb_jdbc`) with no JVM and no custom extensions.
- **Balanced $O(\log N)$ Range Trees:** Single-input numeric tables with $\ge 16$ non-overlapping intervals automatically lower via `SqlRangeTreeOptimizer` into balanced binary `CASE WHEN` trees.
- **Vectorized `IN (...)` Probes:** Multi-value constant equality tests lower to native SQL `IN (...)` / `NOT IN (...)`.
- **Compile-Time Constant Folding:** Input-free decision subgraphs are folded once at generation time via `DuckDbConstantFolder` and `DuckDbNativeCodec`.
- **Bounded `DECIMAL(38, 10)` & FEEL Null Semantics:** Exact decimal casting, divide-by-zero guards (`CASE WHEN rhs = 0 THEN NULL ...`), and `IS NOT DISTINCT FROM` equality.

---

## 4. Verification & Conformance

- **Official OMG DMN TCK (`3,439 / 3,439`, `100.00%` native lowering & `3,439 / 3,439`, `100.00%` live embedded `jdbc:duckdb:` execution parity, `0` fallback, `0` skipped):**
  ```bash
  mvn -Ptck,tck-duckdb -pl dmn-tck-runner -am test -Dtest=DuckDbTckExecutionTest
  ```
- **Live Embedded DuckDB JDBC Parity & Replay (`DmnDuckDbGeneratorTest`):** Verifies multi-stage DRGs, `RangeTree` + `IN`, `for`/`some`/`union`/`count`, and 10,000-row `read_json_auto` JSONL replay live on `jdbc:duckdb:`.
