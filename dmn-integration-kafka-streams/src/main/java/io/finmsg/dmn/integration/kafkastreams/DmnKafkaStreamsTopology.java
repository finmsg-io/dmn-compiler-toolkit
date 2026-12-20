package io.finmsg.dmn.integration.kafkastreams;

import java.util.Objects;
import java.util.function.Supplier;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.streams.kstream.Branched;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Produced;

/**
 * Ergonomic Kafka Streams 4.x DSL helpers for wiring
 * {@link DmnFixedKeyProcessorSupplier} enrichment and OK-vs-DLQ
 * {@code dmn.outcome/1} routing (ADR-0022).
 */
public final class DmnKafkaStreamsTopology {

	private DmnKafkaStreamsTopology() {
	}

	/**
	 * Enriches a {@link KStream} using
	 * {@link DmnTombstonePolicy#PASS_THROUGH_TOMBSTONE}.
	 */
	public static <K, V> KStream<K, DmnOutcomeEnvelope> enrich(KStream<K, V> input, DmnKafkaStreamsEvaluator evaluator,
			DmnRecordCodec<V> codec) {
		return enrich(input, evaluator, codec, DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE);
	}

	/**
	 * Enriches a {@link KStream} using an explicit {@link DmnTombstonePolicy}.
	 */
	public static <K, V> KStream<K, DmnOutcomeEnvelope> enrich(KStream<K, V> input, DmnKafkaStreamsEvaluator evaluator,
			DmnRecordCodec<V> codec, DmnTombstonePolicy tombstonePolicy) {
		Objects.requireNonNull(evaluator, "evaluator");
		return enrich(input, () -> evaluator, codec, tombstonePolicy);
	}

	/**
	 * Enriches a {@link KStream} using a hot-reloadable {@link Supplier} of
	 * {@link DmnKafkaStreamsEvaluator} (ADR-0023).
	 */
	public static <K, V> KStream<K, DmnOutcomeEnvelope> enrich(KStream<K, V> input,
			Supplier<DmnKafkaStreamsEvaluator> evaluatorSupplier, DmnRecordCodec<V> codec,
			DmnTombstonePolicy tombstonePolicy) {
		Objects.requireNonNull(input, "input");
		Objects.requireNonNull(evaluatorSupplier, "evaluatorSupplier");
		Objects.requireNonNull(codec, "codec");
		Objects.requireNonNull(tombstonePolicy, "tombstonePolicy");
		return input.processValues(DmnFixedKeyProcessorSupplier.<K, V>builder(evaluatorSupplier, codec)
				.tombstonePolicy(tombstonePolicy).build());
	}

	/**
	 * Enriches a raw UTF-8 JSON {@link KStream} with lossless exact-decimal parsing
	 * and default {@link DmnTombstonePolicy#PASS_THROUGH_TOMBSTONE}.
	 */
	public static <K> KStream<K, DmnOutcomeEnvelope> enrichJson(KStream<K, String> input,
			DmnKafkaStreamsEvaluator evaluator) {
		return enrich(input, evaluator, DmnLosslessJsonSerde.jsonStringRecordCodec());
	}

	/**
	 * Enriches a raw UTF-8 JSON {@link KStream} using a hot-reloadable evaluator
	 * supplier (ADR-0023).
	 */
	public static <K> KStream<K, DmnOutcomeEnvelope> enrichJson(KStream<K, String> input,
			Supplier<DmnKafkaStreamsEvaluator> evaluatorSupplier) {
		return enrich(input, evaluatorSupplier, DmnLosslessJsonSerde.jsonStringRecordCodec(),
				DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE);
	}

	/**
	 * Enriches a {@link KStream} and splits output records into an OK topic
	 * (including passed-through tombstones) and a DLQ topic for
	 * {@code MALFORMED_INPUT} / {@code EVALUATION_ERROR} /
	 * {@code TARGET_UNSUPPORTED} {@code dmn.outcome/1} envelopes.
	 */
	public static <K, V> void enrichAndRoute(KStream<K, V> input, DmnKafkaStreamsEvaluator evaluator,
			DmnRecordCodec<V> codec, DmnTombstonePolicy tombstonePolicy, String okTopic, String dlqTopic,
			Serde<K> keySerde, Serde<DmnOutcomeEnvelope> outcomeSerde) {
		Objects.requireNonNull(okTopic, "okTopic");
		Objects.requireNonNull(dlqTopic, "dlqTopic");
		Objects.requireNonNull(keySerde, "keySerde");
		Objects.requireNonNull(outcomeSerde, "outcomeSerde");

		KStream<K, DmnOutcomeEnvelope> outcomes = enrich(input, evaluator, codec, tombstonePolicy);
		outcomes.split()
				.branch((k, v) -> v == null || v.isOk(),
						Branched.withConsumer(ks -> ks.to(okTopic, Produced.with(keySerde, outcomeSerde))))
				.defaultBranch(Branched.withConsumer(ks -> ks.to(dlqTopic, Produced.with(keySerde, outcomeSerde))));
	}
}
