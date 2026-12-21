package io.finmsg.dmn.verifier.ortools;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Concrete counterexample proving that two or more rules fire simultaneously on
 * the same input assignment.
 *
 * @param ruleNumbers
 *            1-based rule numbers that all match {@code witnessInputs}
 * @param witnessInputs
 *            concrete input assignment ({@code inputName -> value}) triggering
 *            the overlap
 */
public record OverlapWitness(List<Integer> ruleNumbers, Map<String, Object> witnessInputs) {
	public OverlapWitness {
		ruleNumbers = List.copyOf(Objects.requireNonNull(ruleNumbers, "ruleNumbers"));
		witnessInputs = Collections
				.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(witnessInputs, "witnessInputs")));
	}
}
