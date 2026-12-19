# Apache Kafka Streams 4.x Payment Enrichment Example (`KS-03`)

This example demonstrates deterministic, in-process DMN enrichment inside an **Apache Kafka Streams `4.x`** topology using `dmn-integration-kafka-streams` ([ADR-0029](../../docs/architecture/adr/adr-0029-kafka-streams-integration-and-outcome-contract.md)).

## What it proves

1. **Exact `BigDecimal` precision:** JSON numbers and `{"$dmnType":"decimal","value":"..."}` envelopes are parsed directly to `BigDecimal` via `DmnLosslessJsonSerde` without IEEE-754 `double` truncation.
2. **Full multi-decision evaluation (`"*"`):** Evaluates `InputStatus`, `RiskTier`, and `ReleaseAction` from [`payment-enrichment-v1.decision`](payment-enrichment-v1.decision) in a single in-process `FixedKeyProcessor`.
3. **Tombstone safety:** Kafka tombstones (`key -> null`) pass through untouched by default (`DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE`), preserving log compaction and `KTable` delete semantics.
4. **Poison-pill DLQ routing:** Malformed JSON payloads are wrapped in `dmn.outcome/1` (`status = MALFORMED_INPUT`) and routed to a dedicated DLQ topic via `KStream#split().branch(...)` without crashing the stream thread.
5. **Auditability headers:** Every non-tombstone output record carries `dmn.contract.version`, `dmn.outcome.status`, `dmn.model.digest` (`DMNIR v1.0` canonical SHA-256), `dmn.model.version`, and `dmn.decision.name` in Kafka `RecordHeaders`.

## CI verification

Run the deterministic, broker-free `TopologyTestDriver` verification test:

```bash
mvn -pl dmn-integration-kafka-streams -am test -Dtest=KafkaStreamsEnrichmentExampleTest
```
