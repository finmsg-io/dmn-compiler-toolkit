# ADR-0029 — Microsoft KQL Backend (Azure Data Explorer, Microsoft Fabric & Microsoft Sentinel)

| Field | Value |
| --- | --- |
| Status | Accepted (Target: `v1.7.0`) |
| Decision | ADR-0029 |
| Date | 2026-12-20 |
| Delivery target | `1.7.0` |

## Context

Through Release `1.6.0`, the FinMsg DMN Compiler Toolkit compiles OMG DMN `1.3` / `1.5` / `1.6` models (`3,439 / 3,439` TCK) into Java, Standalone Rust, WebAssembly, Apache Spark SQL (`0` UDFs), Apache Flink SQL (`0` UDFs), gRPC, and Apache Kafka Streams `4.x` (including Panama FFM Rust `cdylib` and Chicory WASM).

Enterprise analytics, real-time telemetry, financial fraud monitoring, and security operations teams running **Azure Data Explorer (ADX)**, **Microsoft Fabric Real-Time Intelligence (Eventhouse)**, and **Microsoft Sentinel** author complex detection, enrichment, and compliance logic in **Kusto Query Language (KQL)**. Hand-translating DMN decision tables into KQL causes rules drift, subtle null/three-valued-logic bugs, and float rounding errors.

This ADR defines the architecture, type mapping, output modes, capability boundaries, and verification strategy for **`io.finmsg.dmn:dmn-generator-kql`**.

---

## Decision

### 1. Module Boundary & Zero-SDK Footprint

- **Maven module:** `io.finmsg.dmn:dmn-generator-kql` (new optional module in the single monorepo per [ADR-0028](adr-0028-release-1-5-capability-and-topology-decision.md)).
- **Compile dependencies:** `dmn-runtime-ir` and `dmn-semantic-analysis` only — **zero Azure SDK, zero Kusto client, zero Spark/Flink/Kafka dependencies, and zero impact on `dmn-runtime`** ([ADR-0017](adr-0017-runtime-independence-and-minimal-dependency-boundary.md)).
- **Input IR:** Lowers `RuntimeOptimizedModel` (after `dmn-optimizer` passes including constant folding and CSE) deterministically into pure KQL source text.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    DMN[".dmn / .decision"] --> Comp["dmn-compiler + dmn-optimizer"]
    Comp --> IR["RuntimeOptimizedModel\n(DMNIR v1.0 SHA-256)"]
    IR --> Pre["DmnTargetPreflight\n(KQL Profile)"]
    IR --> KqlGen["dmn-generator-kql\n(Pure KQL Emitter)"]
    KqlGen --> Tab["Tabular Query\n(let + extend + case)"]
    KqlGen --> Fn["Stored Function\n(.create-or-alter function)"]
    Tab --> ADX["Azure Data Explorer /\nMicrosoft Fabric / Sentinel"]
    Fn --> ADX
```

### 2. Output Modes

1. **Tabular Enrichment Query (`KqlOutputMode.TABULAR_QUERY`):**
   - Emits a self-contained KQL pipeline (`let ...; <InputTable> | extend ... | project ...`) that evaluates requested decisions over any tabular source (ADX table, Fabric Eventhouse stream, or Sentinel log table).
2. **Deployable Stored Function (`KqlOutputMode.STORED_FUNCTION`):**
   - Emits a `.create-or-alter function with (folder="dmn", docstring="...") <FunctionName>(T:(...)) { ... }` DDL statement embedding model name, namespace, and canonical `DMNIR v1.0` SHA-256 metadata for governance and CI/CD deployment.

### 3. Exact FEEL-to-KQL Type & Semantic Mapping

| FEEL Type | KQL Type | Lowering & Precision Contract |
| --- | --- | --- |
| `number` | `decimal` | Native **128-bit exact decimal** (`decimal(...)` literals; never `real` / binary64) |
| `string` | `string` | Exact string literals (`@"..."` / escaped `"..."`) with `strlen`, `substring`, `tolower`, `toupper`, `matches regex` |
| `boolean` | `bool` | Explicit FEEL three-valued null logic (`iff(isnull(...), bool(null), ...)`) |
| `date` / `dateTime` | `datetime` | ISO-8601 `datetime(...)` literals and `datetime_add` / `datetime_diff` |
| `dayTimeDuration` | `timespan` | Native `timespan(...)` arithmetic |
| `context` | `dynamic` | Constructed via `bag_pack(...)`, accessed via `['field']` |
| `list` | `dynamic` | Constructed via `pack_array(...)`, lowered via `array_length`, `set_has_element`, `mv-apply` for bounded filters/quantifiers |
| `null` | Typed `null` | `decimal(null)`, `bool(null)`, `datetime(null)`, `timespan(null)`, `""`/typed dynamic `null` |

### 4. Decision Table & Capability Boundaries

- **Hit Policies:**
  - `UNIQUE` / `FIRST` / `ANY` → `case(cond1, out1, cond2, out2, ..., default)` (with balanced binary range-splitting for large sorted numeric tables).
  - `PRIORITY` → rules sorted by output-value priority order at compile time, lowered to `case(...)`.
  - `COLLECT` (`SUM`, `COUNT`, `MIN`, `MAX`, list) → additive `iff(cond, val, decimal(0))` / `pack_array(...)` expressions without runtime loops.
- **Explicit Preflight (`DmnTargetPreflight`):** Unsupported constructs (e.g., recursive BKMs, higher-order function values passed as data, external Java calls) fail fast with structured `TARGET_UNSUPPORTED` preflight diagnostics rather than silently emitting invalid KQL.

### 5. Verification Strategy

- **Deterministic unit & golden tests:** Fast offline Maven tests validating generated KQL syntax, exact `decimal(...)` literal emission, three-valued null logic, all hit policies, and `DmnTargetPreflight` rejections.
- **Live Kustainer Docker execution parity:** Integration tests running generated KQL against the Linux **Kustainer** container (`mcr.microsoft.com/azuredataexplorer/kustainer-linux`) via HTTP `/v2/rest/query`, asserting exact parity against `DmnRuntime` (auto-skipping gracefully when Docker is unavailable locally).

---

## Consequences

- **Positive:**
  - Brings exact-decimal, auditable DMN compilation natively to Azure Data Explorer, Microsoft Fabric, and Microsoft Sentinel with zero UDFs and zero Azure SDK runtime lock-in.
  - Shares optimizer passes (CSE, balanced range-tree `CASE`, constant folding) directly with `dmn-generator-sparksql` and `dmn-generator-flinksql`.
- **Negative / Trade-offs:**
  - KQL has no open-source in-process JVM engine; live execution parity relies on Docker Kustainer or an ADX cluster.
  - Recursive/higher-order FEEL constructs remain outside native KQL scope and are explicitly flagged by `DmnTargetPreflight`.

## References

- [ADR-0017 — Runtime independence and minimal dependency boundary](adr-0017-runtime-independence-and-minimal-dependency-boundary.md)
- [ADR-0020 — Distributed SQL execution model (Spark & Flink)](adr-0020-distributed-sql-execution-model.md)
- [ADR-0028 — Release 1.5 capability selection and monorepo topology](adr-0028-release-1-5-capability-and-topology-decision.md)
