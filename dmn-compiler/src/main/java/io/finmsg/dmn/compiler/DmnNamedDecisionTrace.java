package io.finmsg.dmn.compiler;

import io.finmsg.dmn.ir.RuntimeHitPolicy;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Human-readable decision execution trace mapped from
 * {@link io.finmsg.dmn.runtime.DmnDecisionTrace} back to compiled model
 * decision names.
 */
public record DmnNamedDecisionTrace(String decisionName, int decisionId, boolean overridden, Object result,
		List<String> evaluatedDependencies, Optional<RuntimeHitPolicy> hitPolicy, List<Integer> matchedRuleIds,
		List<Integer> selectedRuleIds, boolean usedDefaultOutput) {

	public DmnNamedDecisionTrace {
		Objects.requireNonNull(decisionName, "decisionName");
		evaluatedDependencies = List.copyOf(Objects.requireNonNull(evaluatedDependencies, "evaluatedDependencies"));
		hitPolicy = Objects.requireNonNull(hitPolicy, "hitPolicy");
		matchedRuleIds = List.copyOf(Objects.requireNonNull(matchedRuleIds, "matchedRuleIds"));
		selectedRuleIds = List.copyOf(Objects.requireNonNull(selectedRuleIds, "selectedRuleIds"));
	}
}
