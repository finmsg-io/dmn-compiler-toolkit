package io.finmsg.dmn.integration.kafkastreams;

/**
 * Policy governing how Kafka Streams tombstones
 * ({@code record.value() == null}) are handled by
 * {@link DmnFixedKeyProcessorSupplier} (ADR-0022).
 */
public enum DmnTombstonePolicy {
	/**
	 * Default: forward {@code key -> null} downstream untouched without invoking
	 * deserialization or DMN evaluation, preserving log-compaction and
	 * {@code KTable} delete semantics.
	 */
	PASS_THROUGH_TOMBSTONE,

	/**
	 * Drop tombstones silently without forwarding any output record.
	 */
	DROP_TOMBSTONE,

	/**
	 * Evaluate the DMN model with an empty input map ({@code {}}) and emit a
	 * {@code dmn.outcome/1} envelope.
	 */
	EVALUATE_AS_EMPTY
}
