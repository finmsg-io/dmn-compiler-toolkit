package io.finmsg.dmn.runtime;

import io.finmsg.dmn.ir.RuntimeHitPolicy;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Execution trace for a single {@link io.finmsg.dmn.ir.RuntimeDecision}
 * evaluation.
 *
 * <p>
 * Distinguishes {@code matchedRuleIndices} (every rule whose input predicates
 * matched) from {@code selectedRuleIndices} (the rules actually selected by the
 * decision table's hit policy, such as the single winning rule under
 * {@code FIRST} or {@code PRIORITY}), and records
 * {@code evaluatedDependencyIds} (the decision/BKM IDs dynamically read during
 * evaluation, distinct from the static DRG).
 */
public record DmnDecisionTrace(int decisionId, int resultSlot, boolean overridden, Object result,
		List<Integer> evaluatedDependencyIds, List<Integer> evaluatedSlots, Optional<RuntimeHitPolicy> hitPolicy,
		List<Integer> matchedRuleIndices, List<Integer> selectedRuleIndices, boolean usedDefaultOutput) {

	public DmnDecisionTrace {
		if (decisionId < 0 || resultSlot < 0) {
			throw new IllegalArgumentException("decisionId and resultSlot must be non-negative");
		}
		evaluatedDependencyIds = List.copyOf(Objects.requireNonNull(evaluatedDependencyIds, "evaluatedDependencyIds"));
		evaluatedSlots = List.copyOf(Objects.requireNonNull(evaluatedSlots, "evaluatedSlots"));
		hitPolicy = Objects.requireNonNull(hitPolicy, "hitPolicy");
		matchedRuleIndices = List.copyOf(Objects.requireNonNull(matchedRuleIndices, "matchedRuleIndices"));
		selectedRuleIndices = List.copyOf(Objects.requireNonNull(selectedRuleIndices, "selectedRuleIndices"));
	}
}
