package io.finmsg.dmn.integration.kafkastreams;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;

/**
 * Standard Kafka {@link Headers} names and helpers for {@code dmn.outcome/1}
 * zero-deserialization routing and observability (ADR-0022).
 */
public final class DmnOutcomeHeaders {

	public static final String CONTRACT_VERSION_VALUE = "dmn.outcome/1";

	public static final String CONTRACT_VERSION = "dmn.contract.version";
	public static final String OUTCOME_STATUS = "dmn.outcome.status";
	public static final String MODEL_DIGEST = "dmn.model.digest";
	public static final String MODEL_VERSION = "dmn.model.version";
	public static final String DECISION_NAME = "dmn.decision.name";

	private DmnOutcomeHeaders() {
	}

	public static void writeHeaders(Headers headers, DmnOutcomeEnvelope envelope) {
		Objects.requireNonNull(headers, "headers");
		Objects.requireNonNull(envelope, "envelope");
		putUtf8(headers, CONTRACT_VERSION, envelope.contractVersion());
		putUtf8(headers, OUTCOME_STATUS, envelope.status().name());
		if (envelope.modelDigest() != null && !envelope.modelDigest().isBlank()) {
			putUtf8(headers, MODEL_DIGEST, envelope.modelDigest());
		}
		if (envelope.modelVersion() != null && !envelope.modelVersion().isBlank()) {
			putUtf8(headers, MODEL_VERSION, envelope.modelVersion());
		}
		if (envelope.decisionName() != null && !envelope.decisionName().isBlank()) {
			putUtf8(headers, DECISION_NAME, envelope.decisionName());
		}
	}

	public static String readHeader(Headers headers, String key) {
		if (headers == null) {
			return null;
		}
		Header header = headers.lastHeader(key);
		if (header == null || header.value() == null) {
			return null;
		}
		return new String(header.value(), StandardCharsets.UTF_8);
	}

	private static void putUtf8(Headers headers, String key, String value) {
		headers.remove(key);
		headers.add(key, value.getBytes(StandardCharsets.UTF_8));
	}
}
