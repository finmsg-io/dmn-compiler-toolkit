package io.finmsg.dmn.integration.kafkastreams;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Structured non-throwing error payload carried inside a
 * {@link DmnOutcomeEnvelope} when {@link DmnOutcomeEnvelope#status()} is not
 * {@link DmnOutcomeStatus#OK}.
 */
public record DmnOutcomeError(String code, String message, String fieldPath) {

	public DmnOutcomeError {
		Objects.requireNonNull(code, "code");
		Objects.requireNonNull(message, "message");
	}

	public Map<String, Object> toMap() {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("code", code);
		map.put("message", message);
		map.put("fieldPath", fieldPath);
		return map;
	}
}
