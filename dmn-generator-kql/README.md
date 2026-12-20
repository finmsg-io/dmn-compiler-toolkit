# `dmn-generator-kql` — Pure Microsoft KQL Backend

Compiles OMG DMN `1.3` / `1.5` / `1.6` models (`.dmn` XML or `.decision` DSL) directly from optimized DMN Runtime IR into **zero-UDF Microsoft Kusto Query Language (KQL)** for **Azure Data Explorer (ADX)**, **Microsoft Fabric Real-Time Intelligence (Eventhouse)**, and **Microsoft Sentinel**.

- **Zero Azure SDK compile dependencies:** depends only on `dmn-runtime-ir` and `dmn-runtime` (zero Kusto client, zero Spark/Flink/Kafka, zero impact on `dmn-runtime`).
- **Exact 128-bit arithmetic:** every FEEL `number` lowers to native KQL `decimal(...)` (never binary64 `real`), preserving exact financial and threshold boundaries.
- **100.00% OMG DMN TCK native lowering:** `3,439 / 3,439` pinned official OMG DMN TCK cases lower to pure native KQL (`0` fallback, `-Ptck,tck-kql`), plus live Docker **Kustainer** (`mcr.microsoft.com/azuredataexplorer/kustainer-linux:latest`) execution parity tests in CI.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    DMN[".dmn / .decision"] --> Comp["dmn-compiler + dmn-optimizer"]
    Comp --> IR["RuntimeOptimizedModel"]
    IR --> Pre["DmnTargetPreflight (kql)"]
    IR --> Gen["DmnKqlGenerator\n(Zero Azure SDK)"]
    Gen --> Tab["AllDecisions.kql\n(Tabular | extend pipeline)"]
    Gen --> Fn["CreateFunction.kql\n(.create-or-alter function)"]
    Tab --> ADX["Azure Data Explorer /\nFabric RTI / Sentinel"]
    Fn --> ADX
```

## Maven Dependency

```xml
<dependency>
    <groupId>io.finmsg.dmn</groupId>
    <artifactId>dmn-generator-kql</artifactId>
    <version>1.7.0</version>
</dependency>
```

## Quick Start (Java API)

```java
DmnCompiledModel compiled = new DmnCompiler()
        .compile(source, resolver, DmnCompilerOptions.optimized())
        .compiledModel().orElseThrow();

Map<Integer, String> slots = new LinkedHashMap<>();
compiled.inputSlots().forEach((name, slot) -> slots.put(slot, name));
compiled.decisionSlots().forEach((name, slot) -> slots.put(slot, name));

DmnKqlGeneratorOptions options = DmnKqlGeneratorOptions.tabularQuery("PaymentEvents", slots)
        .withPassthroughColumns(List.of("EventId", "Timestamp"))
        .withMetadata(compiled.modelName(), compiled.namespace(), dmnirSha256);

DmnKqlGeneratorResult result = new DmnKqlGenerator().generate(compiled.optimizedModel(), options);
String tabularQuery = result.tabularQuery();       // AllDecisions.kql
String storedFunction = result.storedFunctionDdl(); // CreateFunction.kql
```

## Quick Start (`dmnc` CLI)

```bash
# Tabular enrichment query
dmnc compile fraud.decision --target kql --input-table PaymentEvents --out fraud.kql

# Deployable stored function DDL
dmnc compile fraud.decision --target kql --mode function --function-name ScoreFraud --out fraud-fn.kql
```

## Exact FEEL → KQL Type Mapping

| FEEL Type | KQL Type | Exact Lowering |
| --- | --- | --- |
| `number` | `decimal` | Native 128-bit `decimal(...)` literals; division-by-zero returns `decimal(null)` |
| `string` | `string` | Escaped double-quoted strings with `strlen`, `substring`, `tolower`, `toupper`, `matches regex` |
| `boolean` | `bool` | Explicit FEEL three-valued null logic (`and`, `or`, `not`) |
| `date` / `dateTime` | `datetime` | ISO-8601 `datetime(...)` literals |
| `dayTimeDuration` | `timespan` | Native `totimespan(...)` arithmetic |
| `context` / `list` | `dynamic` | `bag_pack(...)`, `pack_array(...)`, `mv-expand`, `array_slice`, `set_has_element` |

See the full [Microsoft KQL Developer Guide](../docs/guides/kql-developer-guide.md) and [ADR-0029](../docs/architecture/adr/adr-0029-microsoft-kql-backend.md).
