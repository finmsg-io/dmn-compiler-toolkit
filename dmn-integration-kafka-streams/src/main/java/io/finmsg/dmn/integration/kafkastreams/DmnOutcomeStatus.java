package io.finmsg.dmn.integration.kafkastreams;

/**
 * Outcome status taxonomy for {@code dmn.outcome/1} in Kafka Streams topologies
 * (aligned with ADR-0022 and {@code docs/specs/decision-devx-contracts-v1.md}).
 */
public enum DmnOutcomeStatus {
	OK(0), EVALUATION_ERROR(1), MALFORMED_INPUT(3), TARGET_UNSUPPORTED(4);

	private final int code;

	DmnOutcomeStatus(int code) {
		this.code = code;
	}

	public int code() {
		return code;
	}
}
