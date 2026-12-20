# `dmn-integration-kafka-streams`

In-process, deterministic **DMN 1.3 / 1.5 / 1.6** evaluation for **Apache Kafka Streams `4.x`** topologies ([ADR-0022](../docs/architecture/adr/adr-0022-kafka-streams-integration-and-outcome-contract.md)).

- **100.00% OMG DMN TCK verified (`3,439 / 3,439`):** Every official CL2/CL3 case passes end-to-end through `DmnKafkaStreamsTopology`, `DmnLosslessJsonSerde`, `DmnOutcomeEnvelope` (`dmn.outcome/1`), and `TopologyTestDriver` (`-Ptck,tck-kafka`).
- **Minimal runtime footprint:** Compiles against `dmn-runtime`, `dmn-runtime-ir`, `dmn-ir-codec`, and `slf4j-api` only. `kafka-streams` (`4.1.0`) and `avro` (`1.12.1`) are declared `provided` — zero `dmn-compiler`, XML, ANTLR, or Jackson/Gson transitive dependencies.
- **Three built-in lossless codecs:** Lossless JSON (`DmnLosslessJsonSerde`), Protobuf (`DmnProtobufRecordCodec`), and Apache Avro `logicalType: decimal` (`DmnAvroRecordCodec`), plus the pluggable `DmnRecordCodec<V>` SPI.
- **Tombstone & poison-pill safe:** Kafka tombstones (`key -> null`) pass through untouched by default (`DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE`), FEEL `null` results emit a valid `OK` envelope, and malformed inputs or domain errors route cleanly to a DLQ topic without crashing stream threads.

---

## Architecture & Role Diagrams

### For Architects & Engineering Managers — Zero-Hop In-Process Execution

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    subgraph Authoring["1. Author & Verify (Build Time)"]
        DMN[".dmn / .decision"] --> Comp["dmn-compiler"]
        Comp --> IR["DMNIR v1.0 (.dmnir)\nCanonical SHA-256"]
        Comp --> Gen["Generated Java\n(zero reflection)"]
    end

    subgraph Runtime["2. Apache Kafka Streams 4.x Service (Zero Network Hops)"]
        InTopic[("Input Topic\nJSON / Protobuf / Avro")] --> Codec["DmnRecordCodec\n(Exact BigDecimal)"]
        Codec --> Proc["DmnFixedKeyProcessor\n(Immutable, Thread-Safe)"]
        IR -.-> Proc
        Gen -.-> Proc
        Proc -->|OK / Tombstone| OutTopic[("Enriched Topic\ndmn.outcome/1 + Headers")]
        Proc -->|MALFORMED / ERROR| DlqTopic[("DLQ / Quarantine Topic\nStructured Diagnostic")]
    end
```

### For Developers — Topology & `dmn.outcome/1` Routing

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Rec["Incoming FixedKeyRecord (K, V)"] --> IsNull{"value == null?\n(Kafka Tombstone)"}
    IsNull -->|Yes: PASS_THROUGH| Pass["Forward (K, null) unchanged"]
    IsNull -->|Yes: DROP| Drop["Drop record"]
    IsNull -->|No| Decode["DmnRecordCodec.decodeInputs(V)"]
    Decode -->|Malformed / NaN| Malformed["DmnOutcomeEnvelope\nstatus = MALFORMED_INPUT (3)"]
    Decode -->|Exact Map| Eval["DmnKafkaStreamsEvaluator\n(DmnRuntime or Generated Java)"]
    Eval -->|Success incl. FEEL null| Ok["DmnOutcomeEnvelope\nstatus = OK (0)"]
    Eval -->|Runtime Error| Err["DmnOutcomeEnvelope\nstatus = EVALUATION_ERROR (1)"]
    Ok --> Headers["Attach dmn.outcome/1 RecordHeaders"]
    Malformed --> Dlq["Route to DLQ Topic"]
    Err --> Dlq
    Headers --> Enriched["Route to Enriched Topic"]
```

### For DevOps / SRE — Deployment, Auditability & Failure Isolation

```mermaid
%%{init: {'theme':'neutral'}}%%
sequenceDiagram
    participant P as Producer (JSON/Proto/Avro)
    participant K as Kafka 4.x KRaft Cluster
    participant S as Kafka Streams Pod (N Tasks)
    participant E as Enriched Topic
    participant D as DLQ Topic

    P->>K: Publish record (exact decimals)
    K->>S: Deliver partition record
    Note over S: In-process evaluation (no RPC, no thread-blocking)<br/>Headers: dmn.contract.version, dmn.model.digest,<br/>dmn.model.version, dmn.outcome.status
    alt Valid payload & evaluation
        S->>E: DmnOutcomeEnvelope (OK) + audit headers
    else Malformed payload or domain error
        S->>D: DmnOutcomeEnvelope (MALFORMED_INPUT / EVALUATION_ERROR)
        Note over S: Stream thread stays healthy (zero crash loops)
    end
```

---

## Maven Dependency

```xml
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
```

For Avro `logicalType: decimal` records, also include `org.apache.avro:avro` (`1.12.1` or compatible) in your application.

---

## Quickstart

```java
Serde<DmnOutcomeEnvelope> envelopeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();

StreamsBuilder builder = new StreamsBuilder();
DmnKafkaStreamsTopology.enrichAndRoute(
        builder.stream("payments.raw", Consumed.with(Serdes.String(), Serdes.String())),
        evaluator,
        DmnLosslessJsonSerde.jsonStringRecordCodec(), // or DmnProtobufRecordCodec.instance() / DmnAvroRecordCodec.instance()
        DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE,
        "payments.enriched",
        "payments.dlq",
        Serdes.String(),
        envelopeSerde);
```

See the full [Apache Kafka Streams 4.x Developer Guide](../docs/guides/kafka-streams-developer-guide.md), [User Manual](../docs/guides/user-manual.md), and runnable example in [examples/kafka-streams-enrichment/](../examples/kafka-streams-enrichment/).
