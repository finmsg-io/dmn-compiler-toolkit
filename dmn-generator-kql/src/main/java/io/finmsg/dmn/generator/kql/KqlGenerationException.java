package io.finmsg.dmn.generator.kql;

/**
 * Thrown when a DMN Runtime IR construct cannot be lowered safely into pure
 * Microsoft KQL (for example, external Java BKMs or recursive user-defined
 * functions).
 */
public final class KqlGenerationException extends UnsupportedOperationException {

	private final String code;

	public KqlGenerationException(String code, String message) {
		super(message);
		this.code = code;
	}

	public String code() {
		return code;
	}
}
