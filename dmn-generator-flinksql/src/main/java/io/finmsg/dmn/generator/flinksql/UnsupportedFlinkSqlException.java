package io.finmsg.dmn.generator.flinksql;

/**
 * Thrown when a DMN Runtime IR construct cannot be lowered to pure stateless
 * Apache Flink SQL and {@code hybridUdfFallback} is disabled.
 */
public final class UnsupportedFlinkSqlException extends RuntimeException {

	public UnsupportedFlinkSqlException(String message) {
		super(message);
	}
}
