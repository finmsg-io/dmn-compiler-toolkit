package io.finmsg.dmn.verifier.ortools;

import io.finmsg.dmn.ir.RuntimeHitPolicy;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Formal CP-SAT verification report for a single DMN decision table (ADR-0030).
 */
public record DmnTableHealthProof(String decisionName, RuntimeHitPolicy hitPolicy, int ruleCount,
		ProofStatus completenessStatus, List<Map<String, Object>> gapWitnesses, ProofStatus overlapStatus,
		List<OverlapWitness> overlapWitnesses, List<DeadRuleFinding> deadRules,
		Map<Integer, Map<String, Object>> liveRuleWitnesses, List<String> unsupportedReasons, long solveTimeMs) {

	public DmnTableHealthProof {
		Objects.requireNonNull(decisionName, "decisionName");
		Objects.requireNonNull(hitPolicy, "hitPolicy");
		Objects.requireNonNull(completenessStatus, "completenessStatus");
		gapWitnesses = gapWitnesses.stream().map(m -> Collections.unmodifiableMap(new LinkedHashMap<>(m))).toList();
		Objects.requireNonNull(overlapStatus, "overlapStatus");
		overlapWitnesses = List.copyOf(Objects.requireNonNull(overlapWitnesses, "overlapWitnesses"));
		deadRules = List.copyOf(Objects.requireNonNull(deadRules, "deadRules"));
		Map<Integer, Map<String, Object>> copyLive = new LinkedHashMap<>();
		for (var e : Objects.requireNonNull(liveRuleWitnesses, "liveRuleWitnesses").entrySet()) {
			copyLive.put(e.getKey(), Collections.unmodifiableMap(new LinkedHashMap<>(e.getValue())));
		}
		liveRuleWitnesses = Collections.unmodifiableMap(copyLive);
		unsupportedReasons = List.copyOf(Objects.requireNonNull(unsupportedReasons, "unsupportedReasons"));
	}

	/** Returns {@code true} when completeness is formally proved (no gaps). */
	public boolean isComplete() {
		return completenessStatus == ProofStatus.PROVED;
	}

	/**
	 * Returns {@code true} when disjointness is formally proved (no conflicting
	 * overlaps).
	 */
	public boolean isDisjoint() {
		return overlapStatus == ProofStatus.PROVED;
	}

	/** Returns {@code true} when at least one rule is proved dead or shadowed. */
	public boolean hasDeadRules() {
		return !deadRules.isEmpty();
	}

	/**
	 * Returns {@code true} when the table is proved complete, has no conflicting
	 * overlaps (for {@code UNIQUE} / {@code ANY}), and has zero dead/shadowed
	 * rules.
	 */
	public boolean isHealthy() {
		boolean overlapOk = overlapStatus == ProofStatus.PROVED
				|| (hitPolicy != RuntimeHitPolicy.UNIQUE && hitPolicy != RuntimeHitPolicy.ANY);
		return isComplete() && overlapOk && !hasDeadRules() && unsupportedReasons.isEmpty();
	}
}
