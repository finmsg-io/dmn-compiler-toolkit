package io.finmsg.dmn.integration.kafkastreams;

import java.util.Map;

/**
 * Pluggable SPI converting a Kafka record value {@code V} into exact FEEL input
 * bindings ({@code Map<String, Object>}) for
 * {@link DmnFixedKeyProcessorSupplier}.
 *
 * <p>
 * Implementations must preserve exact {@link java.math.BigDecimal} precision
 * and throw {@link DmnRecordCodecException} on malformed payloads rather than
 * silently defaulting missing fields to {@code {}}.
 */
@FunctionalInterface
public interface DmnRecordCodec<V> {

	Map<String, Object> decodeInputs(V value) throws DmnRecordCodecException;
}
