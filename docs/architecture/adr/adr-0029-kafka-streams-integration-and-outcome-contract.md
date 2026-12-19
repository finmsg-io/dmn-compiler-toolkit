# ADR-0029 — Kafka Streams 4.x Integration, Lossless Serde, and `dmn.outcome/1` Envelope Contract (`KS-01`)

| Field | Value |
| --- | --- |
| Status | Proposed (Drafted for `KS-01` ratification) |
| Decision | ADR-0029 |
| Date | 2026-12-19 |
| Work Package | `KS-01` (`IDEA-022` — Apache Kafka Streams Integration) |
| Delivery target | `1.6.0` |

## Context

Through Release `1.5.2`, the FinMsg DMN Compiler Toolkit delivers 100.00% OMG DMN TCK compliance (`3,437 / 3,437`) across 8 execution backends (interpreter, generated Java, portable Java, standalone Rust + Arrow FFI, WebAssembly, Apache Spark SQL, Apache Flink SQL, and gRPC), frozen portable `DMNIR v1.0` with canonical-wire SHA-256 digests ([ADR-0027](adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)), zero-overhead-when-disabled execution tracing (`evaluateWithTrace`), and ratified exact-value / outcome contracts (`DmnValueCodec` and `dmn.outcome/1` in [Unified Decision DevX Contracts](../../specs/decision-devx-contracts-v1.md)).

Event-driven JVM services running **Apache Kafka Streams** frequently need deterministic, low-latency, in-process DMN evaluation on streaming topologies (enrichment, routing, compliance gating, and policy replay) without introducing:

- remote RPC hops on Kafka Streams processing threads;
- lossy JSON `double` / IEEE-754 binary64 numeric rounding on financial `BigDecimal` values;
- unhandled poison-pill `StreamsException` crash loops on malformed payloads or domain evaluation errors;
- broken Kafka tombstone semantics on log-compacted topics and `KTable` state stores; or
- Kafka client dependency leakage into the zero-dependency `dmn-runtime` core ([ADR-0017](adr-0017-runtime-independence-and-minimal-dependency-boundary.md)).

This ADR (`KS-01`) pins the foundational version line, JDK/runtime matrix, initial lossless serde, tombstone/null/domain-error envelope contract (`dmn.outcome/1`), and Maven module boundary before implementation of `dmn-integration-kafka-streams` begins.

---

## Decision

### 1. Apache Kafka 4.x Release Line

- **Pinned release line:** **Apache Kafka `4.x`** (`org.apache.kafka:kafka-streams`, targeting the `4.0.x`+ KRaft-only line, zero ZooKeeper dependencies).
- **Processor API target:** Build directly on the modern Kafka Streams 4.x `FixedKeyProcessor` / `FixedKeyProcessorSupplier` and `Processor` / `ProcessorSupplier` APIs (no deprecated `Transformer` / `ValueTransformer` APIs removed in Kafka 4.0).
- **Dependency scope:** Declare `org.apache.kafka:kafka-streams` as `provided` in `dmn-integration-kafka-streams` so host applications pin their exact `4.x` patch version without transitive classpath conflicts. Declare `org.apache.kafka:kafka-streams-test-utils` in `test` scope for deterministic, broker-free `TopologyTestDriver` verification in CI.

### 2. JDK & Runtime Matrix

| Dimension | Pinned Baseline (`1.6.0`) | Rationale |
| --- | --- | --- |
| **Build & CI JDK** | **JDK 25** (`maven.compiler.release = 25`) | Matches the toolkit reactor baseline in root `pom.xml` and CI matrix |
| **Execution engines** | In-process **`dmn-runtime`** (`DMNIR v1.0` interpreter, with optional `evaluateWithTrace`) and **zero-reflection Generated Java** (`dmn-generator-java` adapter) | Sub-millisecond, zero-network, deterministic execution on Kafka Streams task threads |
| **Thread safety & state** | Immutable compiled models / evaluators shared safely across stream threads and tasks; zero mutable per-record fields on evaluator instances | Matches Kafka Streams task concurrency and [ADR-0005](adr-0005-immutable-intermediate-representations.md) |
| **Time semantics** | Evaluation reads explicit input fields and optionally exposes Kafka `FixedKeyRecord.timestamp()` via an explicit input binding; no hidden wall-clock dependency during deterministic replay | Enables reproducible topic replay and `TopologyTestDriver` parity |
| **Out of scope** | Remote gRPC calls inside stream processors, reflection-based POJO binding, and Kafka Connect sink/source plugins | Keeps hot-path latency predictable and avoids [ADR-0013](adr-0013-no-reflection-in-generated-code.md) violations |

### 3. Initial Lossless Serde Strategy

- **Initial built-in serde (`1.6.0` Phase 1):** Ship a **Lossless DMN JSON Serde** (`DmnLosslessJsonSerde`) aligned bit-for-bit with the ratified `DmnValueCodec` contract (`docs/assets/exact-value-codec-vectors-v1.json`):
  - **Exact decimals:** Parse JSON numbers directly into `java.math.BigDecimal` and serialize via `BigDecimal#toPlainString()` (never through `double`). Accept `{"$dmnType": "decimal", "value": "..."}` envelopes for JavaScript/polyglot producers.
  - **Explicit `null` vs. missing:** Preserve explicit `null` map entries distinctly from absent keys.
  - **Temporals & collections:** Losslessly round-trip `$dmnType` tagged `date`, `time`, `dateTime`, and `duration` values alongside nested lists and contexts.
  - **Minimal dependencies:** Reuse the toolkit's exact-value codec without forcing Jackson/Gson or Schema Registry dependencies onto adopters who do not use them.
- **Extensible codec SPI (Phase 2 ready):** Expose a narrow `DmnRecordCodec<T>` SPI (converting between host record value `T` and `Map<String, Object>` / typed generated input records) so **Apache Avro (`logicalType: decimal`)**, **Protobuf**, and **Schema Registry** serdes can be layered cleanly in follow-on slices without altering processor or envelope semantics.

### 4. Tombstone, `null`, and Domain-Error Envelope Contract (`dmn.outcome/1`)

Kafka Streams topologies must distinguish four fundamentally different record states without conflating them:

| Record / Evaluation Case | Default Behavior | `dmn.outcome/1` Status | Kafka Header / Routing Semantics |
| --- | --- | --- | --- |
| **Kafka Tombstone (`record.value() == null`)** | **`PASS_THROUGH_TOMBSTONE`** (default): forward `key -> null` unchanged without invoking DMN or deserialization | *(none — raw tombstone)* | Preserves log compaction and `KTable` delete semantics. Opt-in `DmnTombstonePolicy` alternatives: `DROP_TOMBSTONE` or `EVALUATE_AS_EMPTY`. |
| **Valid evaluation returning non-null or FEEL `null`** | Emit `DmnOutcomeEnvelope` (`contractVersion = "dmn.outcome/1"`) containing `result` (which may legally be `null`), `modelDigest`, `modelVersion`, `decisionName`, and optional `trace` | `OK` | `dmn.outcome.status=OK`; FEEL `null` is a valid domain result, never converted into a Kafka tombstone |
| **Malformed input / deserialization failure** | Catch and wrap in `DmnOutcomeEnvelope` with structured error diagnostic (`message`, `fieldPath` if known) instead of throwing an uncaught `StreamsException` | `MALFORMED_INPUT` (`3`) | `dmn.outcome.status=MALFORMED_INPUT`; routable to a DLQ topic via `KStream#split().branch(...)` |
| **Runtime / domain evaluation error** | Catch and wrap in `DmnOutcomeEnvelope` with structured diagnostic, `modelDigest`, and optional partial trace | `EVALUATION_ERROR` (`1`) | `dmn.outcome.status=EVALUATION_ERROR`; routable to a DLQ / quarantine topic without halting the stream thread |

#### Standard Kafka `RecordHeaders`

Every non-tombstone output record carries lightweight UTF-8 headers for zero-deserialization routing, metrics, and audit:

- `dmn.contract.version`: `dmn.outcome/1`
- `dmn.outcome.status`: `OK` | `MALFORMED_INPUT` | `EVALUATION_ERROR` | `TARGET_UNSUPPORTED`
- `dmn.model.digest`: canonical `DMNIR v1.0` SHA-256 hex digest (per [ADR-0027](adr-0027-dmnir-v1-compatibility-and-canonical-digest.md))
- `dmn.model.version`: caller-supplied or artifact metadata version string (when present)
- `dmn.decision.name`: evaluated target decision name (or `*` for full model evaluation)

#### Envelope Payload Fields (`dmn.outcome/1`)

```json
{
  "contractVersion": "dmn.outcome/1",
  "status": "OK",
  "modelDigest": "sha256:...",
  "modelVersion": "1.5.2",
  "decisionName": "ReleaseAction",
  "result": "AUTO_RELEASE",
  "error": null,
  "trace": null
}
```

- `trace` is omitted/`null` unless tracing is explicitly enabled (preserving zero-overhead-when-disabled semantics).
- `error` (populated only when `status != OK`) carries `{ "code", "message", "fieldPath" }` and never leaks raw stack traces by default.

### 5. `dmn-integration-kafka-streams` Module Boundary

- **Maven coordinates:** `io.finmsg.dmn:dmn-integration-kafka-streams` (new optional reactor module in the monorepo, preserving [ADR-0028](adr-0028-release-1-5-capability-and-topology-decision.md) single-monorepo governance).
- **Strict dependency boundary (preserving [ADR-0017](adr-0017-runtime-independence-and-minimal-dependency-boundary.md)):**
  - **Allowed `compile` dependencies:** `dmn-runtime`, `dmn-runtime-ir`, `dmn-ir-codec` (for loading frozen `DMNIR v1.0` artifacts and computing canonical SHA-256 digests), and `org.slf4j:slf4j-api`.
  - **Allowed `provided` dependencies:** `org.apache.kafka:kafka-streams` (`4.x`).
  - **Allowed `test` dependencies:** `org.apache.kafka:kafka-streams-test-utils`, `dmn-compiler`, `dmn-generator-java`, `junit-jupiter`, `assertj-core`.
  - **Disallowed `compile` dependencies:** `dmn-compiler`, `dmn-frontend-xml`, `dmn-frontend-dsl`, `dmn-feel-parser`, `dmn-semantic-analysis`, `dmn-lsp`, `dmn-grpc`, `dmn-generator-sparksql`, `dmn-generator-flinksql`.
  - **`dmn-runtime` impact:** Zero changes or Kafka dependencies added to `dmn-runtime`.
- **Shared exact-value codec placement:** Extract or reuse `DmnValueCodec` / `DmnOutcomeStatus` in a runtime-accessible package (without pulling `dmn-compiler` into `dmn-integration-kafka-streams`) so CLI, MCP, and Kafka Streams share one canonical lossless JSON codec and `dmn.outcome/1` enum.
- **Initial public API surface (`io.finmsg.dmn.integration.kafkastreams`):**
  - `DmnKafkaStreamsEvaluator` — immutable, thread-safe wrapper over `DmnRuntime` (`DMNIR v1.0`) or a generated Java decision function.
  - `DmnFixedKeyProcessorSupplier<K, V>` — Kafka Streams 4.x `FixedKeyProcessorSupplier` applying `DmnTombstonePolicy`, `DmnRecordCodec<V>`, evaluation, header propagation, and `DmnOutcomeEnvelope` emission.
  - `DmnOutcomeEnvelope` & `DmnOutcomeHeaders` — immutable `dmn.outcome/1` payload and header constants.
  - `DmnTombstonePolicy` — `PASS_THROUGH_TOMBSTONE` (default), `DROP_TOMBSTONE`, `EVALUATE_AS_EMPTY`.
  - `DmnLosslessJsonSerde` & `DmnRecordCodec<V>` — lossless exact-decimal JSON serde and pluggable codec SPI.

---

## Consequences

- **Positive:**
  - Adopters gain a native, zero-network, deterministic Kafka Streams 4.x integration that preserves exact `BigDecimal` precision, Kafka tombstone semantics, and poison-pill safety out of the box.
  - `dmn-runtime` remains completely free of Kafka dependencies, and `dmn-integration-kafka-streams` stays lightweight by loading frozen `DMNIR v1.0` artifacts or generated Java classes directly.
  - `dmn.outcome/1` unifies status semantics across CLI (`dmnc`), MCP (`dmn-lsp --mcp`), and Kafka Streams topologies.
- **Negative / Trade-offs:**
  - Targeting Kafka 4.x excludes legacy Kafka 3.x / ZooKeeper-era `Transformer` APIs; users on Kafka 3.x must either upgrade to 4.x or wrap `DmnRuntime` directly.
  - Avro / Protobuf / Schema Registry serdes are deferred to a follow-on slice behind the `DmnRecordCodec<V>` SPI rather than bundled in `KS-01`/`KS-02`.
- **Reversibility:**
  - Because `dmn-integration-kafka-streams` is an isolated optional module consuming frozen `DMNIR v1.0` and `dmn-runtime`, its internal APIs and additional serdes can evolve independently without affecting core compiler or TCK modules.

## References

- [ADR-0005 — Immutable intermediate representations](adr-0005-immutable-intermediate-representations.md)
- [ADR-0013 — No reflection in generated code](adr-0013-no-reflection-in-generated-code.md)
- [ADR-0017 — Runtime independence and minimal dependency boundary](adr-0017-runtime-independence-and-minimal-dependency-boundary.md)
- [ADR-0027 — DMNIR `v1` compatibility and canonical-wire digest](adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)
- [ADR-0028 — Release 1.5.0 capability selection and topology decision](adr-0028-release-1-5-capability-and-topology-decision.md)
- [Unified Decision DevX Contracts (`dmn.outcome/1` & `DmnValueCodec`)](../../specs/decision-devx-contracts-v1.md)
