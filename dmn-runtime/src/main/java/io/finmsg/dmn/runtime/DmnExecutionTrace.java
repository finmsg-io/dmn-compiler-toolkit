package io.finmsg.dmn.runtime;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Ordered execution trace produced by
 * {@link DmnRuntime#evaluateWithTrace(io.finmsg.dmn.ir.RuntimeModel, java.util.Map)}.
 */
public record DmnExecutionTrace(List<DmnDecisionTrace> decisions) {
	public DmnExecutionTrace {
		decisions = List.copyOf(Objects.requireNonNull(decisions, "decisions"));
	}

	public Optional<DmnDecisionTrace> decision(int decisionId) {
		for (DmnDecisionTrace trace : decisions) {
			if (trace.decisionId() == decisionId) {
				return Optional.of(trace);
			}
		}
		return Optional.empty();
	}
}
