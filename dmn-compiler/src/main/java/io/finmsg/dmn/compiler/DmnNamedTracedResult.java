package io.finmsg.dmn.compiler;

import io.finmsg.dmn.runtime.DmnExecutionTrace;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Combined named decision outputs and explainable execution trace from
 * {@link DmnCompiledModel#evaluateWithTrace(Map)}.
 */
public record DmnNamedTracedResult(Map<String, Object> outputs, List<DmnNamedDecisionTrace> decisions,
		DmnExecutionTrace rawTrace) {

	public DmnNamedTracedResult {
		outputs = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(outputs, "outputs")));
		decisions = List.copyOf(Objects.requireNonNull(decisions, "decisions"));
		Objects.requireNonNull(rawTrace, "rawTrace");
	}

	public Optional<DmnNamedDecisionTrace> decision(String decisionName) {
		for (DmnNamedDecisionTrace d : decisions) {
			if (d.decisionName().equals(decisionName)) {
				return Optional.of(d);
			}
		}
		return Optional.empty();
	}
}
