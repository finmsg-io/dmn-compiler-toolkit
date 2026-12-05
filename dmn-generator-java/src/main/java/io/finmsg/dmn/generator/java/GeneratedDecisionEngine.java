package io.finmsg.dmn.generator.java;

import java.util.Map;

/** Stable invocation contract implemented by generated DMN decision engines. */
public interface GeneratedDecisionEngine {

	Object[] evaluate(Object[] inputSlots);

	/**
	 * Demand-driven evaluation of a single target decision slot (computes only its
	 * transitive dependency closure).
	 */
	default Object evaluateDecision(int resultSlot, Object[] inputSlots) {
		Object[] slots = evaluate(inputSlots);
		return (resultSlot >= 0 && resultSlot < slots.length) ? slots[resultSlot] : null;
	}

	default Object evaluateInvocable(String invocableName, Map<String, Object> inputs) {
		return null;
	}
}
