package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.DmnNamedDecisionTrace;
import io.finmsg.dmn.compiler.DmnNamedTracedResult;
import io.finmsg.dmn.compiler.diff.DmnPolicyDiff;
import java.math.BigDecimal;
import java.util.*;

/**
 * Exact-decimal interactive boundary stepper ({@code R16-16}).
 *
 * <p>
 * Steps a numeric input path (e.g. {@code Amount} or {@code Payment.Amount})
 * across {@code [start, end]} using exact {@link BigDecimal} arithmetic (never
 * IEEE-754 binary64 floating point) and identifies every flip point where any
 * decision output or selected rule changes.
 */
public final class DmnBoundaryStepper {

	public static final int MAX_STEPS = 200;

	public record StepPoint(BigDecimal value, Map<String, Object> outputs, Map<String, List<Integer>> selectedRules,
			boolean outputFlipped, boolean ruleFlipped) {
	}

	public record StepReport(String fieldPath, BigDecimal start, BigDecimal end, BigDecimal step,
			List<StepPoint> points, List<BigDecimal> flipValues) {
	}

	private DmnBoundaryStepper() {
	}

	public static StepReport step(DmnCompiledModel model, Map<String, Object> baseInputs, String fieldPath,
			BigDecimal start, BigDecimal end, BigDecimal step, String targetDecision) {
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(fieldPath, "fieldPath");
		Objects.requireNonNull(start, "start");
		Objects.requireNonNull(end, "end");
		Objects.requireNonNull(step, "step");
		if (fieldPath.isBlank()) {
			throw new IllegalArgumentException("fieldPath must not be blank");
		}
		if (step.compareTo(BigDecimal.ZERO) <= 0) {
			throw new IllegalArgumentException("step must be > 0, got " + step.toPlainString());
		}
		if (start.compareTo(end) > 0) {
			throw new IllegalArgumentException(
					"start (" + start.toPlainString() + ") must be <= end (" + end.toPlainString() + ")");
		}

		List<StepPoint> points = new ArrayList<>();
		List<BigDecimal> flipValues = new ArrayList<>();
		Map<String, Object> prevOutputs = null;
		Map<String, List<Integer>> prevSelected = null;

		BigDecimal current = start;
		int count = 0;
		while (current.compareTo(end) <= 0 && count < MAX_STEPS) {
			Map<String, Object> copy = deepCopyMap(baseInputs == null ? Map.of() : baseInputs);
			setNestedValue(copy, fieldPath, current);
			DmnNamedTracedResult traced = model.evaluateWithTrace(copy);

			Map<String, Object> outputs = new LinkedHashMap<>();
			Map<String, List<Integer>> selected = new LinkedHashMap<>();
			for (var e : traced.outputs().entrySet()) {
				if (targetDecision == null || targetDecision.isBlank() || targetDecision.equals(e.getKey())) {
					outputs.put(e.getKey(), e.getValue());
				}
			}
			for (DmnNamedDecisionTrace dt : traced.decisions()) {
				if (targetDecision == null || targetDecision.isBlank() || targetDecision.equals(dt.decisionName())) {
					selected.put(dt.decisionName(), dt.selectedRuleIds());
				}
			}

			boolean outFlip = false;
			boolean ruleFlip = false;
			if (prevOutputs != null) {
				for (String dec : outputs.keySet()) {
					if (!DmnPolicyDiff.feelEquals(prevOutputs.get(dec), outputs.get(dec))) {
						outFlip = true;
					}
					if (!Objects.equals(prevSelected.get(dec), selected.get(dec))) {
						ruleFlip = true;
					}
				}
				if (outFlip || ruleFlip) {
					flipValues.add(current);
				}
			}

			points.add(new StepPoint(current, outputs, selected, outFlip, ruleFlip));
			prevOutputs = outputs;
			prevSelected = selected;
			current = current.add(step);
			count++;
		}
		return new StepReport(fieldPath, start, end, step, List.copyOf(points), List.copyOf(flipValues));
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> deepCopyMap(Map<String, Object> map) {
		Map<String, Object> copy = new LinkedHashMap<>();
		for (var e : map.entrySet()) {
			Object v = e.getValue();
			if (v instanceof Map<?, ?> sub) {
				copy.put(e.getKey(), deepCopyMap((Map<String, Object>) sub));
			} else if (v instanceof List<?> list) {
				copy.put(e.getKey(), new ArrayList<>(list));
			} else {
				copy.put(e.getKey(), v);
			}
		}
		return copy;
	}

	@SuppressWarnings("unchecked")
	private static void setNestedValue(Map<String, Object> root, String fieldPath, BigDecimal value) {
		String[] parts = fieldPath.split("\\.");
		Map<String, Object> cur = root;
		for (int i = 0; i < parts.length - 1; i++) {
			String seg = parts[i].trim();
			Object next = cur.get(seg);
			if (next instanceof Map<?, ?> m) {
				cur = (Map<String, Object>) m;
			} else {
				Map<String, Object> created = new LinkedHashMap<>();
				cur.put(seg, created);
				cur = created;
			}
		}
		cur.put(parts[parts.length - 1].trim(), value);
	}
}
