# Apache Kafka Streams 4.x Developer Guide

Last reviewed: 2026-12-19 (`v1.6.0` / `KS-01`–`KS-04`)

This guide shows how to evaluate compiled DMN 1.3 / 1.5 / 1.6 models **in-process** inside **Apache Kafka Streams `4.x`** topologies using `io.finmsg.dmn:dmn-integration-kafka-streams` ([ADR-0022](../architecture/adr/adr-0022-kafka-streams-integration-and-outcome-contract.md)).

## Key Properties

- **Apache Kafka `4.x` native:** Targets Kafka Streams `4.1.0` (`FixedKeyProcessor` / `FixedKeyProcessorSupplier`, KRaft-only, zero deprecated `Transformer` APIs).
- **Minimal runtime footprint:** Depends only on `dmn-runtime`, `dmn-runtime-ir`, `dmn-ir-codec`, and `slf4j-api`, with `org.apache.kafka:kafka-streams` declared `provided`. No compiler, XML, ANTLR, or Jackson/Gson dependencies are pulled into your streaming service.
- **Exact `BigDecimal` precision:** Built-in `DmnLosslessJsonSerde` conforms bit-for-bit to `docs/assets/exact-value-codec-vectors-v1.json` — JSON numbers parse directly to `BigDecimal` and serialize via `BigDecimal#toPlainString()` without IEEE-754 `double` rounding, and `$dmnType` temporals (`date`, `time`, `dateTime`, `duration`) round-trip losslessly.
- **Tombstone & poison-pill safe:** Kafka tombstones (`key -> null`) pass through untouched by default (`DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE`), FEEL `null` results emit a valid `OK` envelope (never a tombstone), and malformed payloads or domain evaluation errors emit typed `dmn.outcome/1` envelopes routable to a DLQ topic without crashing the stream thread.
- **Full OMG DMN TCK verified:** Verified **`3,439 / 3,439` (`100.00%`)** official CL2/CL3 cases end-to-end through `DmnKafkaStreamsTopology`, `DmnLosslessJsonSerde`, and `TopologyTestDriver` (`mvn -Ptck,tck-kafka -pl dmn-tck-runner -am test -Dtest=KafkaStreamsTckExecutionTest`).

---

## 1. Maven Dependencies

Add `dmn-integration-kafka-streams` alongside your application's `kafka-streams` `4.x` dependency:

```xml
<dependencies>
    <dependency>
        <groupId>io.finmsg.dmn</groupId>
        <artifactId>dmn-integration-kafka-streams</artifactId>
        <version>1.6.0</version>
    </dependency>
    <dependency>
        <groupId>org.apache.kafka</groupId>
        <artifactId>kafka-streams</artifactId>
        <version>4.1.0</version>
    </dependency>
</dependencies>
```

For broker-free unit testing, add `org.apache.kafka:kafka-streams-test-utils` (`test` scope).

---

## 2. Wiring a Kafka Streams Topology

Pair `Serdes.String()` on the input topic with `DmnFixedKeyProcessorSupplier.forLosslessJson(evaluator)` so malformed JSON is caught inside the processor and routed cleanly to your DLQ topic rather than failing inside Kafka's deserialization exception handler:

```java
Serde<DmnOutcomeEnvelope> envelopeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();

StreamsBuilder builder = new StreamsBuilder();
DmnKafkaStreamsTopology.enrichAndRoute(
        builder.stream("payments.raw", Consumed.with(Serdes.String(), Serdes.String())),
        evaluator,
        DmnLosslessJsonSerde.jsonStringRecordCodec(),
        DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE,
        "payments.enriched",
        "payments.dlq",
        Serdes.String(),
        envelopeSerde);
```

For custom branching or intermediate stream transformations, call `DmnKafkaStreamsTopology.enrichJson(stream, evaluator)` or attach `DmnFixedKeyProcessorSupplier.forLosslessJson(evaluator).build()` directly via `KStream#processValues(...)`.

### Evaluator Modes & Pluggable Execution Runtimes ([ADR-0023](../architecture/adr/adr-0023-kafka-streams-pluggable-execution-runtimes.md))

`DmnKafkaStreamsEvaluator` is immutable and thread-safe across all Kafka Streams task threads. All four execution runtimes plug into the exact same `DmnKafkaStreamsTopology` and `dmn.outcome/1` contract:

1. **Zero-reflection Generated Java (`forFunction`):** Default low-latency JVM hot path wrapping a `dmn-generator-java` decision function directly.
2. **Hot-Reloadable `DmnRuntime` (`forRuntimeModel` + `DmnReloadableEvaluator`):** Evaluates a compiled `RuntimeModel` directly (with optional `traceEnabled = true`). Wrap in `DmnReloadableEvaluator.of(initial)` (`AtomicReference`) and pass it to `DmnKafkaStreamsTopology.enrichJson(stream, reloadable)` to hot-swap policies mid-stream without `javac` or topology restarts — updating `dmn.model.digest` and `dmn.model.version` headers atomically on every record.
3. **Linux `x86_64` / `aarch64` Rust `cdylib` via JDK 25 Panama FFM (`DmnRustFfmEvaluator`):** For heavy models on uniform Linux Kubernetes pods (`--enable-native-access=ALL-UNNAMED`), compile `.dmnir` via `dmn-generator-rust --target cdylib` into a native `.so` and load it with `DmnRustFfmEvaluator.load(soPath, decisionName, digest, version).toEvaluator()` (zero external Java dependencies, zero JVM GC during evaluation).
4. **Sandboxed Embedded WebAssembly (`DmnWasmEvaluator`):** Executes OS-independent `.wasm` binaries from `dmn-generator-rust --target wasm` inside pure-Java Chicory (`com.dylibso.chicory:runtime`, `provided` scope) with `ThreadLocal` isolated linear memory — ideal for memory-sandboxed, hot-swappable policy bundles from a compacted Kafka topic.

```java
// Example: Atomic hot-reload (works with DmnRuntime, Generated Java, Rust FFM, or WASM)
DmnReloadableEvaluator reloadable = DmnReloadableEvaluator.of(
        DmnWasmEvaluator.fromWasmPath(wasmPath, "Violation Points", "", "1.6.0-wasm").toEvaluator());
DmnKafkaStreamsTopology.enrichJson(stream, reloadable)
        .to("decisions.out", Produced.with(Serdes.String(), DmnLosslessJsonSerde.outcomeEnvelopeSerde()));
// Later, swap atomically on policy update:
reloadable.reload(nextEvaluator);
```

Compute the canonical `DMNIR v1.0` SHA-256 digest (`sha256:<64-hex>`) from any `.dmnir` artifact via:

```java
String modelDigest = DmnKafkaStreamsEvaluator.canonicalDigestOfDmnIr(dmnirBytes);
```

---

## 3. Tombstone Policies & `dmn.outcome/1` Contract

| Input / Outcome | Behavior | `dmn.outcome.status` Header |
| --- | --- | --- |
| Kafka tombstone (`value == null`) | `PASS_THROUGH_TOMBSTONE` (default): forwards `key -> null` untouched. Alternatives: `DROP_TOMBSTONE`, `EVALUATE_AS_EMPTY`. | *(tombstone — no envelope)* |
| Valid evaluation (including FEEL `null`) | Emits `DmnOutcomeEnvelope` with `status = OK` and `result` (which may be `null`) | `OK` |
| Malformed JSON / codec error | Emits `DmnOutcomeEnvelope` with `error.fieldPath` and `error.message` (no `StreamsException`) | `MALFORMED_INPUT` |
| Runtime / domain evaluation error | Emits `DmnOutcomeEnvelope` with structured error diagnostic | `EVALUATION_ERROR` |

Every non-tombstone output record carries UTF-8 Kafka `RecordHeaders` for zero-deserialization routing and observability:

- `dmn.contract.version` (`dmn.outcome/1`)
- `dmn.outcome.status` (`OK` | `MALFORMED_INPUT` | `EVALUATION_ERROR` | `TARGET_UNSUPPORTED`)
- `dmn.model.digest` (`sha256:...`)
- `dmn.model.version` (caller-supplied version string)
- `dmn.decision.name` (evaluated decision name or `*`)

### Deterministic Event-Time Binding

Avoid wall-clock calls during stream replay by optionally binding the Kafka record timestamp (`FixedKeyRecord#timestamp()`) into the input map when absent:

```java
DmnFixedKeyProcessorSupplier.<String>forLosslessJson(evaluator)
        .recordTimestampInputKey("EventTimestampMs")
        .build();
```

### Protobuf & Apache Avro (`logicalType: decimal`) Codecs

`DmnProtobufRecordCodec` is built in (zero additional dependencies) and decodes arbitrary Protobuf `MessageOrBuilder` payloads (`DynamicMessage`, generated `.proto` classes, `google.protobuf.Struct`, `Timestamp`, and `Duration`) into exact FEEL inputs, rejecting `NaN`/`Infinity` into `MALFORMED_INPUT`:

```java
DmnKafkaStreamsTopology.enrichAndRoute(
        builder.stream("payments.proto", Consumed.with(Serdes.String(), protoSerde)),
        evaluator,
        DmnProtobufRecordCodec.forProtoFieldNames(),
        DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE,
        "payments.enriched",
        "payments.dlq",
        Serdes.String(),
        DmnLosslessJsonSerde.outcomeEnvelopeSerde());
```

`DmnAvroRecordCodec` is also built in (`org.apache.avro:avro` declared `provided`, so non-Avro services pull zero Avro transitive dependencies) and decodes `GenericRecord` / `SpecificRecord` payloads including `logicalType: decimal` (`bytes` and `fixed`), temporal logical types (`date`, `time-millis`, `time-micros`, `timestamp-millis`, `timestamp-micros`, `local-timestamp-*`), nested records, arrays, maps, and nullable unions without IEEE-754 `double` rounding:

```java
DmnKafkaStreamsTopology.enrichAndRoute(
        builder.stream("payments.avro", Consumed.with(Serdes.String(), avroSerde)),
        evaluator,
        DmnAvroRecordCodec.instance(),
        DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE,
        "payments.enriched",
        "payments.dlq",
        Serdes.String(),
        DmnLosslessJsonSerde.outcomeEnvelopeSerde());
```

For custom wire formats, implement the single-method `DmnRecordCodec<V>` SPI without changing processor or `dmn.outcome/1` semantics.

---

## 4. Architecture & Operational Diagrams

### Architects & Engineering Managers — Zero-Hop In-Process Execution

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    DMN[".dmn / .decision"] --> Comp["dmn-compiler (Build Time)"]
    Comp --> IR["DMNIR v1.0 + SHA-256"]
    Comp --> Gen["Generated Java (Zero Reflection)"]
    InTopic[("Kafka Input Topic\nJSON / Protobuf / Avro")] --> Codec["DmnRecordCodec\n(Exact BigDecimal)"]
    Codec --> Proc["DmnFixedKeyProcessor\n(In-Process, Thread-Safe)"]
    IR -.-> Proc
    Gen -.-> Proc
    Proc -->|OK / Tombstone| OutTopic[("Enriched Topic\ndmn.outcome/1 + Headers")]
    Proc -->|MALFORMED / ERROR| DlqTopic[("DLQ Topic\nStructured Diagnostic")]
```

### DevOps & SRE — Partition Isolation & Audit Headers

```mermaid
%%{init: {'theme':'neutral'}}%%
sequenceDiagram
    participant P as Producer
    participant K as Kafka 4.x KRaft Broker
    participant S as Kafka Streams Pod (N Tasks)
    participant E as Enriched Topic
    participant D as DLQ Topic

    P->>K: Publish record (JSON / Protobuf / Avro)
    K->>S: Deliver partition record
    Note over S: Zero-network evaluation + dmn.outcome/1 headers<br/>(dmn.model.digest, dmn.model.version, dmn.outcome.status)
    alt Valid evaluation (incl. FEEL null)
        S->>E: DmnOutcomeEnvelope (OK)
    else Malformed payload or evaluation error
        S->>D: DmnOutcomeEnvelope (MALFORMED_INPUT / EVALUATION_ERROR)
    end
```

---

## 5. Runnable Example, Throughput & Verification

- **Runnable example:** `examples/kafka-streams-enrichment/` (`payment-enrichment-v1.decision` and `KafkaStreamsEnrichmentExampleTest`)
- **Real-broker KRaft test:** `KafkaStreamsKRaftBrokerTest` (Testcontainers `apache/kafka-native:4.1.0`, runs automatically when Docker is available)
- **Full OMG DMN TCK (`3,439 / 3,439`):** `mvn -Ptck,tck-kafka -pl dmn-tck-runner -am test -Dtest=KafkaStreamsTckExecutionTest`
- **Throughput benchmark (`dmn-benchmarks`):** `KafkaStreamsThroughputBenchmarkTest` (`50,000` `traffic-violation.dmn` records through `TopologyTestDriver` + `DmnLosslessJsonSerde` + `dmn.outcome/1` envelope, 1 thread): **`9,446 records/s`** (`105.9 µs/record`) with Generated Java (`forFunction`) vs. **`3,513 records/s`** (`284.7 µs/record`) with `DmnRuntime`.

```bash
mvn -pl dmn-integration-kafka-streams -am test
```
