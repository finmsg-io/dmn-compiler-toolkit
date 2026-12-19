package io.finmsg.dmn.integration.kafkastreams;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable {@code dmn.outcome/1} Kafka Streams output envelope (ADR-0029).
 *
 * <p>
 * Distinguishes valid FEEL {@code null} results
 * ({@code status == OK, result == null}) from Kafka tombstones
 * ({@code record.value() == null}) and structured deserialization / domain
 * evaluation errors ({@code status != OK}).
 */
public record DmnOutcomeEnvelope(String contractVersion, DmnOutcomeStatus status, String modelDigest,
		String modelVersion, String decisionName, Object result, DmnOutcomeError error,
		List<Map<String, Object>> trace) {

	public DmnOutcomeEnvelope {
		Objects.requireNonNull(contractVersion, "contractVersion");
		Objects.requireNonNull(status, "status");
		Objects.requireNonNull(decisionName, "decisionName");
		trace = trace == null ? null : List.copyOf(trace);
	}

	public boolean isOk() {
		return status == DmnOutcomeStatus.OK;
	}

	public static DmnOutcomeEnvelope ok(String modelDigest, String modelVersion, String decisionName, Object result,
			List<Map<String, Object>> trace) {
		return new DmnOutcomeEnvelope(DmnOutcomeHeaders.CONTRACT_VERSION_VALUE, DmnOutcomeStatus.OK, modelDigest,
				modelVersion, decisionName, result, null, trace);
	}

	public static DmnOutcomeEnvelope malformedInput(String modelDigest, String modelVersion, String decisionName,
			String message, String fieldPath) {
		return new DmnOutcomeEnvelope(DmnOutcomeHeaders.CONTRACT_VERSION_VALUE, DmnOutcomeStatus.MALFORMED_INPUT,
				modelDigest, modelVersion, decisionName, null,
				new DmnOutcomeError(DmnOutcomeStatus.MALFORMED_INPUT.name(), message, fieldPath), null);
	}

	public static DmnOutcomeEnvelope evaluationError(String modelDigest, String modelVersion, String decisionName,
			String message, String fieldPath, List<Map<String, Object>> trace) {
		return new DmnOutcomeEnvelope(DmnOutcomeHeaders.CONTRACT_VERSION_VALUE, DmnOutcomeStatus.EVALUATION_ERROR,
				modelDigest, modelVersion, decisionName, null,
				new DmnOutcomeError(DmnOutcomeStatus.EVALUATION_ERROR.name(), message, fieldPath), trace);
	}

	public static DmnOutcomeEnvelope targetUnsupported(String modelDigest, String modelVersion, String decisionName,
			String message) {
		return new DmnOutcomeEnvelope(DmnOutcomeHeaders.CONTRACT_VERSION_VALUE, DmnOutcomeStatus.TARGET_UNSUPPORTED,
				modelDigest, modelVersion, decisionName, null,
				new DmnOutcomeError(DmnOutcomeStatus.TARGET_UNSUPPORTED.name(), message, null), null);
	}

	public Map<String, Object> toMap() {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("contractVersion", contractVersion);
		map.put("status", status.name());
		map.put("modelDigest", modelDigest);
		map.put("modelVersion", modelVersion);
		map.put("decisionName", decisionName);
		map.put("result", result);
		map.put("error", error == null ? null : error.toMap());
		map.put("trace", trace);
		return map;
	}
}
