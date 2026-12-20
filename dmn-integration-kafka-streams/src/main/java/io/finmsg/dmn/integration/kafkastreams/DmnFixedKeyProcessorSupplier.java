package io.finmsg.dmn.integration.kafkastreams;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.apache.kafka.streams.processor.api.FixedKeyProcessor;
import org.apache.kafka.streams.processor.api.FixedKeyProcessorContext;
import org.apache.kafka.streams.processor.api.FixedKeyProcessorSupplier;
import org.apache.kafka.streams.processor.api.FixedKeyRecord;

/**
 * Apache Kafka Streams 4.x {@link FixedKeyProcessorSupplier} executing a
 * {@link DmnKafkaStreamsEvaluator} in-process and emitting
 * {@code dmn.outcome/1} {@link DmnOutcomeEnvelope} records with standard
 * {@link DmnOutcomeHeaders} (ADR-0022).
 *
 * <p>
 * Preserves record keys and timestamps, honors {@link DmnTombstonePolicy}
 * (defaulting to {@link DmnTombstonePolicy#PASS_THROUGH_TOMBSTONE}), and routes
 * malformed inputs and domain evaluation errors into typed
 * {@code dmn.outcome/1} envelopes rather than crashing the stream thread.
 */
public final class DmnFixedKeyProcessorSupplier<K, V> implements FixedKeyProcessorSupplier<K, V, DmnOutcomeEnvelope> {

	private final DmnKafkaStreamsEvaluator evaluator;
	private final DmnRecordCodec<V> recordCodec;
	private final DmnTombstonePolicy tombstonePolicy;
	private final String recordTimestampInputKey;

	private DmnFixedKeyProcessorSupplier(DmnKafkaStreamsEvaluator evaluator, DmnRecordCodec<V> recordCodec,
			DmnTombstonePolicy tombstonePolicy, String recordTimestampInputKey) {
		this.evaluator = Objects.requireNonNull(evaluator, "evaluator");
		this.recordCodec = Objects.requireNonNull(recordCodec, "recordCodec");
		this.tombstonePolicy = Objects.requireNonNull(tombstonePolicy, "tombstonePolicy");
		this.recordTimestampInputKey = recordTimestampInputKey;
	}

	public static <K, V> Builder<K, V> builder(DmnKafkaStreamsEvaluator evaluator, DmnRecordCodec<V> recordCodec) {
		return new Builder<>(evaluator, recordCodec);
	}

	public static <K> Builder<K, String> forLosslessJson(DmnKafkaStreamsEvaluator evaluator) {
		return new Builder<>(evaluator, DmnLosslessJsonSerde.jsonStringRecordCodec());
	}

	@Override
	public FixedKeyProcessor<K, V, DmnOutcomeEnvelope> get() {
		return new DmnFixedKeyProcessor();
	}

	public static final class Builder<K, V> {
		private final DmnKafkaStreamsEvaluator evaluator;
		private final DmnRecordCodec<V> recordCodec;
		private DmnTombstonePolicy tombstonePolicy = DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE;
		private String recordTimestampInputKey;

		private Builder(DmnKafkaStreamsEvaluator evaluator, DmnRecordCodec<V> recordCodec) {
			this.evaluator = Objects.requireNonNull(evaluator, "evaluator");
			this.recordCodec = Objects.requireNonNull(recordCodec, "recordCodec");
		}

		public Builder<K, V> tombstonePolicy(DmnTombstonePolicy policy) {
			this.tombstonePolicy = Objects.requireNonNull(policy, "policy");
			return this;
		}

		/**
		 * Optionally binds the Kafka {@link FixedKeyRecord#timestamp()} (epoch millis
		 * as {@code java.math.BigDecimal}) under {@code inputKey} when not already
		 * supplied in the decoded record payload, avoiding wall-clock non-determinism
		 * during deterministic stream replay.
		 */
		public Builder<K, V> recordTimestampInputKey(String inputKey) {
			this.recordTimestampInputKey = inputKey;
			return this;
		}

		public DmnFixedKeyProcessorSupplier<K, V> build() {
			return new DmnFixedKeyProcessorSupplier<>(evaluator, recordCodec, tombstonePolicy, recordTimestampInputKey);
		}
	}

	private final class DmnFixedKeyProcessor implements FixedKeyProcessor<K, V, DmnOutcomeEnvelope> {

		private FixedKeyProcessorContext<K, DmnOutcomeEnvelope> context;

		@Override
		public void init(FixedKeyProcessorContext<K, DmnOutcomeEnvelope> context) {
			this.context = context;
		}

		@Override
		public void process(FixedKeyRecord<K, V> record) {
			if (record.value() == null) {
				switch (tombstonePolicy) {
					case PASS_THROUGH_TOMBSTONE -> context.forward(record.withValue(null));
					case DROP_TOMBSTONE -> {
						// Intentionally dropped
					}
					case EVALUATE_AS_EMPTY -> forwardEnvelope(record, evaluateWithOptionalTimestamp(Map.of(), record));
				}
				return;
			}

			Map<String, Object> inputs;
			try {
				inputs = recordCodec.decodeInputs(record.value());
				if (inputs == null) {
					forwardEnvelope(record,
							DmnOutcomeEnvelope.malformedInput(evaluator.modelDigest(), evaluator.modelVersion(),
									evaluator.decisionName(), "Record codec returned null input map", "$"));
					return;
				}
			} catch (DmnRecordCodecException ex) {
				forwardEnvelope(record,
						DmnOutcomeEnvelope.malformedInput(evaluator.modelDigest(), evaluator.modelVersion(),
								evaluator.decisionName(),
								ex.getMessage() != null ? ex.getMessage() : "Malformed input payload", ex.fieldPath()));
				return;
			} catch (RuntimeException ex) {
				forwardEnvelope(record,
						DmnOutcomeEnvelope.malformedInput(evaluator.modelDigest(), evaluator.modelVersion(),
								evaluator.decisionName(),
								ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName(), "$"));
				return;
			}

			forwardEnvelope(record, evaluateWithOptionalTimestamp(inputs, record));
		}

		private DmnOutcomeEnvelope evaluateWithOptionalTimestamp(Map<String, Object> inputs,
				FixedKeyRecord<K, V> record) {
			if (recordTimestampInputKey != null && !recordTimestampInputKey.isBlank()
					&& !inputs.containsKey(recordTimestampInputKey)) {
				Map<String, Object> enriched = new LinkedHashMap<>(inputs);
				enriched.put(recordTimestampInputKey, java.math.BigDecimal.valueOf(record.timestamp()));
				return evaluator.evaluate(enriched);
			}
			return evaluator.evaluate(inputs);
		}

		private void forwardEnvelope(FixedKeyRecord<K, V> record, DmnOutcomeEnvelope envelope) {
			FixedKeyRecord<K, DmnOutcomeEnvelope> out = record.withValue(envelope);
			DmnOutcomeHeaders.writeHeaders(out.headers(), envelope);
			context.forward(out);
		}
	}
}
