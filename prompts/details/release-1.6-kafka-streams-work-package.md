# Release 1.6.0 work package — Apache Kafka Streams 4.x Integration & TCK 3,439 Conformance

Date: 2026-12-19. Status: **active (`feature/prep-v1.6.0`)** — follows `v1.5.2` (`main` `5a7837c5`).

## Execution progress (`feature/prep-v1.6.0`)

| Slice | Priority | Status | Key verified evidence |
| --- | --- | --- | --- |
| `KS-01` | High | Done | Authored [ADR-0029](../../docs/architecture/adr/adr-0029-kafka-streams-integration-and-outcome-contract.md) pinning Apache Kafka `4.x`, JDK 25, lossless exact-decimal JSON serde, `dmn.outcome/1` envelope/headers + tombstone policies, and `dmn-integration-kafka-streams` module boundary |
| `KS-02` | High | Done | Added `dmn-integration-kafka-streams` (`kafka.version = 4.1.0` `provided`, zero `dmn-compiler` compile deps) with `DmnKafkaStreamsEvaluator`, `DmnFixedKeyProcessorSupplier`, `DmnLosslessJsonCodec`/`Serde`, `dmn.outcome/1` envelope & headers, `DmnTombstonePolicy`, and `TopologyTestDriver` + golden-vector tests |
| `KS-03` | High | Done | Added CI-verified `examples/kafka-streams-enrichment/` (`KafkaStreamsEnrichmentExampleTest`), [Apache Kafka Streams 4.x Developer Guide](../../docs/guides/kafka-streams-developer-guide.md), Starlight sidebar wiring, `docs/capabilities.md` entry, calibrated JaCoCo floor (`75.0%`), and upgraded GitHub Actions to Node 24 (`v7`) |
| `KS-04` | Medium | Done | Added `DmnKafkaStreamsTopology` (`enrich`, `enrichJson`, `enrichAndRoute`), zero-new-dependency `DmnProtobufRecordCodec` (`Struct`, `DynamicMessage`, `Timestamp`, `Duration`), 16-thread concurrency stress test, and `DmnRuntime` vs. `DmnJavaGenerator` Kafka Streams parity test (14/14 tests, `79.80%` JaCoCo line coverage) |
| `TCK-01` | High | Done | Upgraded pinned `tck-official` submodule to `83608b156ec261462f55d9826ea11bc44f3d9c7d` (**`3,439` TCs** — adding `#753` imported child inputs and decisions), fixed cross-namespace `DecisionService` lowering across semantic analysis/IR/DMNIR/gRPC, verified **3,439 / 3,439 (100.00%)** across `optimized-interpreter`, `optimized-generated-java`, `optimized-generated-portable-java`, `optimized-generated-sparksql-hybrid` (`0` fallback), `optimized-generated-flinksql-hybrid` (`0` fallback), `optimized-generated-grpc`, `optimized-generated-typed-grpc`, and **Apache Kafka Streams 4.x** (`-Ptck,tck-kafka` / `KafkaStreamsTckExecutionTest`, 20.15s), regenerated the `3,439`-case `.dmnir` archive, and updated TCK ratchet baseline & docs |
