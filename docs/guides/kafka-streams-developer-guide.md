# Apache Kafka Streams 4.x Developer Guide

Last reviewed: 2026-12-19 (`v1.6.0` / `KS-01`–`KS-04`)

This guide shows how to evaluate compiled DMN 1.3 / 1.5 / 1.6 models **in-process** inside **Apache Kafka Streams `4.x`** topologies using `io.finmsg.dmn:dmn-integration-kafka-streams` ([ADR-0029](../architecture/adr/adr-0029-kafka-streams-integration-and-outcome-contract.md)).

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

### Evaluator Modes

`DmnKafkaStreamsEvaluator` is immutable and thread-safe across all Kafka Streams task threads:

1. **In-process `DmnRuntime` (`forRuntimeModel`):** Evaluates a compiled `RuntimeModel` directly, with optional zero-overhead-when-disabled execution tracing (`traceEnabled = true` populates `outcome.trace()`). Pass `"*"` as `targetDecisionName` to return all decisions as a map, or a single decision name (e.g. `"ReleaseAction"`).
2. **Zero-reflection Generated Java (`forFunction`):** Wraps a `dmn-generator-java` decision function directly for maximum hot-path throughput:

```java
DmnKafkaStreamsEvaluator evaluator = DmnKafkaStreamsEvaluator.forFunction(
        "ReleaseAction",
        modelDigest,
        "v1",
        inputs -> MyGeneratedModel.evaluateReleaseAction(inputs));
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

### Protobuf & Custom Codecs (Avro / Schema Registry)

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

For **Apache Avro (`logicalType: decimal`)** or Schema Registry record types, implement the `DmnRecordCodec<V>` functional interface without changing processor or `dmn.outcome/1` semantics:

```java
DmnRecordCodec<GenericRecord> avroCodec = record -> mapAvroFieldsToBigDecimalMap(record);
var processor = DmnFixedKeyProcessorSupplier.<String, GenericRecord>builder(evaluator, avroCodec).build();
```

---

## 4. Runnable Example & Verification

See `examples/kafka-streams-enrichment/` (`payment-enrichment-v1.decision` and `KafkaStreamsEnrichmentExampleTest`) for a complete broker-free `TopologyTestDriver` example verified in CI:

```bash
mvn -pl dmn-integration-kafka-streams -am test
```
