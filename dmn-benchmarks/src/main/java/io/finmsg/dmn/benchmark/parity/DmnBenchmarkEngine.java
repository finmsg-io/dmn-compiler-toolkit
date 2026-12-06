package io.finmsg.dmn.benchmark.parity;

import java.util.Map;

/**
 * SPI for any DMN execution engine participating in the R14-01 / R14-02
 * cross-provider parity oracle and benchmark harness.
 */
public interface DmnBenchmarkEngine {

	enum Category {
		INTERPRETER, COMPILER
	}

	/** Stable display identifier (e.g., {@code "toolkit-generated-java"}). */
	String engineId();

	/** Engine classification for fair reporting (interpreter vs. AOT compiler). */
	Category category();

	/** Compiles or loads the given workload and returns a reusable evaluator. */
	PreparedWorkload prepare(CrossProviderWorkload workload) throws Exception;

	interface PreparedWorkload {
		Object evaluateTarget(Map<String, Object> inputs) throws Exception;
	}

	/**
	 * Thrown when an engine legitimately does not support a DMN construct used by a
	 * workload (e.g., BKMs in Camunda 7 / Fluxnova); recorded transparently rather
	 * than hidden.
	 */
	final class UnsupportedWorkloadException extends RuntimeException {
		public UnsupportedWorkloadException(String message) {
			super(message);
		}
	}
}
