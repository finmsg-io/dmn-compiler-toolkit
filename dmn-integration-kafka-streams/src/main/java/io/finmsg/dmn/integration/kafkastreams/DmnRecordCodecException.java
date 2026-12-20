package io.finmsg.dmn.integration.kafkastreams;

/**
 * Checked/unchecked exception raised by {@link DmnRecordCodec} when an incoming
 * Kafka record payload cannot be decoded into exact FEEL inputs.
 */
public final class DmnRecordCodecException extends RuntimeException {

	private final String fieldPath;

	public DmnRecordCodecException(String message, String fieldPath) {
		super(message);
		this.fieldPath = fieldPath;
	}

	public DmnRecordCodecException(String message, String fieldPath, Throwable cause) {
		super(message, cause);
		this.fieldPath = fieldPath;
	}

	public String fieldPath() {
		return fieldPath;
	}
}
