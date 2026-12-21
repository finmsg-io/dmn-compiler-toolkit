package io.finmsg.dmn.verifier.ortools;

import java.util.List;
import java.util.Objects;

/**
 * Formal finding for a decision-table rule that can never fire or is completely
 * shadowed by higher-precedence rules.
 *
 * @param ruleNumber
 *            1-based rule number in the decision table
 * @param kind
 *            whether the rule is intrinsically unreachable or shadowed
 * @param shadowedByRules
 *            1-based indices of preceding rules that cover this rule (empty
 *            when {@link Kind#UNREACHABLE})
 */
public record DeadRuleFinding(int ruleNumber, Kind kind, List<Integer> shadowedByRules) {

	public enum Kind {
		/** No input in the domain satisfies the rule's own conditions. */
		UNREACHABLE,
		/**
		 * Every input satisfying this rule is already matched by higher-priority
		 * preceding rules under {@code FIRST}, {@code UNIQUE}, or {@code PRIORITY} hit
		 * policy.
		 */
		SHADOWED
	}

	public DeadRuleFinding {
		if (ruleNumber < 1) {
			throw new IllegalArgumentException("ruleNumber must be >= 1");
		}
		Objects.requireNonNull(kind, "kind");
		shadowedByRules = List.copyOf(Objects.requireNonNull(shadowedByRules, "shadowedByRules"));
	}
}
