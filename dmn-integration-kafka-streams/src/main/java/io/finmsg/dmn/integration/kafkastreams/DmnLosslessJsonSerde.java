package io.finmsg.dmn.integration.kafkastreams;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.apache.kafka.common.serialization.Deserializer;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.serialization.Serializer;

/**
 * Lossless exact-decimal JSON {@link Serde} factories and
 * {@link DmnRecordCodec} for Apache Kafka Streams 4.x (ADR-0022).
 *
 * <p>
 * All serializers and deserializers preserve Kafka tombstones ({@code null} in
 * -&gt; {@code null} out) without throwing.
 */
public final class DmnLosslessJsonSerde {

	private DmnLosslessJsonSerde() {
	}

	/**
	 * Returns a {@link DmnRecordCodec} decoding raw UTF-8 JSON {@code String}
	 * record values into exact FEEL input maps. Using {@code Serdes.String()} on
	 * the input topic paired with this codec ensures malformed JSON payloads are
	 * caught inside the processor and routed to {@code dmn.outcome/1}
	 * {@link DmnOutcomeStatus#MALFORMED_INPUT} rather than failing in the Kafka
	 * Streams deserialization exception handler.
	 */
	public static DmnRecordCodec<String> jsonStringRecordCodec() {
		return DmnLosslessJsonCodec::decodeObject;
	}

	/**
	 * Returns a {@link DmnRecordCodec} decoding raw UTF-8 JSON {@code byte[]}
	 * record values into exact FEEL input maps.
	 */
	public static DmnRecordCodec<byte[]> jsonBytesRecordCodec() {
		return bytes -> DmnLosslessJsonCodec.decodeObject(new String(bytes, StandardCharsets.UTF_8));
	}

	/**
	 * Returns a lossless {@link Serde} for {@code Map<String, Object>} FEEL maps.
	 */
	public static Serde<Map<String, Object>> mapSerde() {
		Serializer<Map<String, Object>> serializer = (topic,
				data) -> data == null ? null : DmnLosslessJsonCodec.encodeBytes(data);
		Deserializer<Map<String, Object>> deserializer = (topic, bytes) -> bytes == null
				? null
				: DmnLosslessJsonCodec.decodeObject(new String(bytes, StandardCharsets.UTF_8));
		return Serdes.serdeFrom(serializer, deserializer);
	}

	/**
	 * Returns a lossless {@link Serde} for {@link DmnOutcomeEnvelope}
	 * ({@code dmn.outcome/1}).
	 */
	public static Serde<DmnOutcomeEnvelope> outcomeEnvelopeSerde() {
		Serializer<DmnOutcomeEnvelope> serializer = (topic,
				data) -> data == null ? null : DmnLosslessJsonCodec.encodeBytes(data);
		Deserializer<DmnOutcomeEnvelope> deserializer = (topic, bytes) -> bytes == null
				? null
				: DmnLosslessJsonCodec.decodeEnvelope(new String(bytes, StandardCharsets.UTF_8));
		return Serdes.serdeFrom(serializer, deserializer);
	}
}
