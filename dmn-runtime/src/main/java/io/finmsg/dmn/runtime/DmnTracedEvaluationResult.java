package io.finmsg.dmn.runtime;

import java.util.Objects;

/**
 * Combined evaluation result and execution trace produced by
 * {@link DmnRuntime#evaluateWithTrace(io.finmsg.dmn.ir.RuntimeModel, java.util.Map)}.
 */
public record DmnTracedEvaluationResult(DmnEvaluationResult result, DmnExecutionTrace trace) {
	public DmnTracedEvaluationResult {
		Objects.requireNonNull(result, "result");
		Objects.requireNonNull(trace, "trace");
	}
}
