package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.cli.DmnScenarioSynthesizer;
import io.finmsg.dmn.compiler.diff.DmnPolicyDiff;
import java.math.BigDecimal;
import java.util.*;

/**
 * Bounded counterfactual search ({@code "Why not this other result?"},
 * {@code R16-23} / {@code IDEA-027} {@code P3}).
 *
 * <p>
 * Searches minimal 1-field then 2-field perturbations from {@code baseInputs}
 * within an explicit evaluation budget, strictly honoring
 * {@code immutableFields}. Never invents causal explanations: returns only
 * runtime-confirmed inputs and exact field deltas, or an honest
 * {@link Status#NOT_FOUND_WITHIN_BUDGET} status.
 */
public final class DmnCounterfactualSearcher {

	public static final int DEFAULT_BUDGET = 256;

	public enum Status {
		COUNTERFACTUAL_FOUND, ALREADY_SATISFIED, NOT_FOUND_WITHIN_BUDGET, UNSUPPORTED_TARGET
	}

	/**
	 * Explicit optimality / solver-termination classification surfaced across Java,
	 * CLI JSON, and MCP tool envelopes (never conflating heuristic or time-bounded
	 * feasible results with solver-proven optimality).
	 */
	public enum SolverStatus {
		OPTIMAL, FEASIBLE, INFEASIBLE, TIMEOUT, HEURISTIC, UNSUPPORTED
	}

	public record FieldChange(String field, Object fromValue, Object toValue) {
	}

	public record CounterfactualResult(Status status, SolverStatus solverStatus, String targetDecision,
			Object baselineOutput, Object desiredOutput, List<FieldChange> changedFields,
			Map<String, Object> counterfactualInputs, int evaluatedCandidates, String explanation) {

		public CounterfactualResult(Status status, String targetDecision, Object baselineOutput, Object desiredOutput,
				List<FieldChange> changedFields, Map<String, Object> counterfactualInputs, int evaluatedCandidates,
				String explanation) {
			this(status, status == Status.UNSUPPORTED_TARGET ? SolverStatus.UNSUPPORTED : SolverStatus.HEURISTIC,
					targetDecision, baselineOutput, desiredOutput, changedFields, counterfactualInputs,
					evaluatedCandidates, explanation);
		}
	}

	private DmnCounterfactualSearcher() {
	}

	public static CounterfactualResult search(DmnSource source, DmnModelResolver resolver,
			Map<String, Object> baseInputs, String targetDecision, Object desiredOutput, Set<String> immutableFields,
			int maxEvaluations) {
		return search(source, resolver, baseInputs, targetDecision, desiredOutput, immutableFields, maxEvaluations,
				"heuristic");
	}

	public static CounterfactualResult search(DmnSource source, DmnModelResolver resolver,
			Map<String, Object> baseInputs, String targetDecision, Object desiredOutput, Set<String> immutableFields,
			int maxEvaluations, String solverId) {
		Objects.requireNonNull(source, "source");
		Objects.requireNonNull(resolver, "resolver");
		int budget = maxEvaluations <= 0 ? DEFAULT_BUDGET : Math.min(maxEvaluations, 1000);
		Set<String> immutable = immutableFields == null ? Set.of() : immutableFields;
		Map<String, Object> baseline = baseInputs == null ? Map.of() : new LinkedHashMap<>(baseInputs);

		DmnCompilationResult compiled = new DmnCompiler().compile(source, resolver, DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			return new CounterfactualResult(Status.UNSUPPORTED_TARGET, targetDecision, null, desiredOutput, List.of(),
					null, 0, "Model failed to compile: " + compiled.diagnostics());
		}
		DmnCompiledModel model = compiled.compiledModel().orElseThrow();
		if (targetDecision == null || !model.decisionSlots().containsKey(targetDecision)) {
			return new CounterfactualResult(Status.UNSUPPORTED_TARGET, targetDecision, null, desiredOutput, List.of(),
					null, 0, "Unknown decision '" + targetDecision + "'. Available: " + model.decisionSlots().keySet());
		}

		if (solverId != null && !solverId.isBlank() && !"heuristic".equalsIgnoreCase(solverId.trim())) {
			String wanted = solverId.trim();
			for (DmnCounterfactualSolverProvider provider : ServiceLoader.load(DmnCounterfactualSolverProvider.class)) {
				if (wanted.equalsIgnoreCase(provider.solverId())) {
					return provider.solve(model, baseline, targetDecision, desiredOutput, immutable, budget);
				}
			}
			return new CounterfactualResult(Status.UNSUPPORTED_TARGET, targetDecision, null, desiredOutput, List.of(),
					null, 0, "Unknown or unavailable counterfactual solver '" + wanted
							+ "'. Add optional module io.finmsg.dmn:dmn-verifier-ortools to the classpath for --solver cp-sat.");
		}

		Object baseOut = model.evaluateDecision(targetDecision, baseline);
		if (DmnPolicyDiff.feelEquals(baseOut, desiredOutput)) {
			return new CounterfactualResult(Status.ALREADY_SATISFIED, targetDecision, baseOut, desiredOutput, List.of(),
					baseline, 1, "Baseline inputs already produce desired output on '" + targetDecision + "'.");
		}

		// Collect candidate domain values per mutable input field from synthesized
		// witnesses + type probes
		Map<String, List<Object>> candidatesByField = new LinkedHashMap<>();
		for (String field : model.inputSlots().keySet()) {
			if (!immutable.contains(field)) {
				candidatesByField.put(field, new ArrayList<>());
			}
		}

		try {
			DmnScenarioSynthesizer.SynthesisReport synth = new DmnScenarioSynthesizer().synthesize(source, resolver);
			for (var sc : synth.scenarios()) {
				for (var e : sc.inputs().entrySet()) {
					List<Object> list = candidatesByField.get(e.getKey());
					if (list != null && !containsFeel(list, e.getValue())) {
						list.add(e.getValue());
					}
				}
			}
		} catch (RuntimeException ignored) {
			// Fall back to type-derived probes
		}

		for (var e : candidatesByField.entrySet()) {
			String field = e.getKey();
			List<Object> list = e.getValue();
			Object cur = baseline.get(field);
			if (cur instanceof BigDecimal bd) {
				addUnique(list, BigDecimal.ZERO);
				addUnique(list, bd.subtract(BigDecimal.ONE));
				addUnique(list, bd.add(BigDecimal.ONE));
				addUnique(list, bd.multiply(BigDecimal.valueOf(2)));
			} else if (cur instanceof Boolean b) {
				addUnique(list, !b);
			}
			addUnique(list, null);
		}

		int evaluated = 1;
		List<String> mutableFields = new ArrayList<>(candidatesByField.keySet());

		// Pass 1: single-field minimal perturbations
		for (String field : mutableFields) {
			Object orig = baseline.get(field);
			for (Object candVal : candidatesByField.get(field)) {
				if (evaluated >= budget) {
					return notFound(targetDecision, baseOut, desiredOutput, evaluated);
				}
				if (DmnPolicyDiff.feelEquals(orig, candVal)) {
					continue;
				}
				Map<String, Object> probe = new LinkedHashMap<>(baseline);
				probe.put(field, candVal);
				evaluated++;
				if (matchesTarget(model, targetDecision, probe, desiredOutput)) {
					List<FieldChange> changes = List.of(new FieldChange(field, orig, candVal));
					return new CounterfactualResult(Status.COUNTERFACTUAL_FOUND, targetDecision, baseOut, desiredOutput,
							changes, Collections.unmodifiableMap(probe), evaluated,
							"Runtime-confirmed 1-field counterfactual: changing '" + field + "' from "
									+ DmnValueCodec.canonicalString(orig) + " to "
									+ DmnValueCodec.canonicalString(candVal) + " produces desired output.");
				}
			}
		}

		// Pass 2: two-field perturbations within remaining budget
		for (int i = 0; i < mutableFields.size(); i++) {
			String f1 = mutableFields.get(i);
			Object orig1 = baseline.get(f1);
			for (int j = i + 1; j < mutableFields.size(); j++) {
				String f2 = mutableFields.get(j);
				Object orig2 = baseline.get(f2);
				for (Object v1 : candidatesByField.get(f1)) {
					if (DmnPolicyDiff.feelEquals(orig1, v1)) {
						continue;
					}
					for (Object v2 : candidatesByField.get(f2)) {
						if (evaluated >= budget) {
							return notFound(targetDecision, baseOut, desiredOutput, evaluated);
						}
						if (DmnPolicyDiff.feelEquals(orig2, v2)) {
							continue;
						}
						Map<String, Object> probe = new LinkedHashMap<>(baseline);
						probe.put(f1, v1);
						probe.put(f2, v2);
						evaluated++;
						if (matchesTarget(model, targetDecision, probe, desiredOutput)) {
							List<FieldChange> changes = List.of(new FieldChange(f1, orig1, v1),
									new FieldChange(f2, orig2, v2));
							return new CounterfactualResult(Status.COUNTERFACTUAL_FOUND, targetDecision, baseOut,
									desiredOutput, changes, Collections.unmodifiableMap(probe), evaluated,
									"Runtime-confirmed 2-field counterfactual changing '" + f1 + "' and '" + f2 + "'.");
						}
					}
				}
			}
		}

		return notFound(targetDecision, baseOut, desiredOutput, evaluated);
	}

	private static boolean matchesTarget(DmnCompiledModel model, String decision, Map<String, Object> inputs,
			Object desiredOutput) {
		try {
			Object actual = model.evaluateDecision(decision, inputs);
			return DmnPolicyDiff.feelEquals(actual, desiredOutput);
		} catch (RuntimeException ex) {
			return false;
		}
	}

	private static CounterfactualResult notFound(String decision, Object baseOut, Object desired, int evaluated) {
		return new CounterfactualResult(Status.NOT_FOUND_WITHIN_BUDGET, decision, baseOut, desired, List.of(), null,
				evaluated, "No counterfactual found within budget (" + evaluated
						+ " evaluation(s)). A bounded miss does not prove unreachability.");
	}

	private static boolean containsFeel(List<Object> list, Object val) {
		for (Object existing : list) {
			if (DmnPolicyDiff.feelEquals(existing, val)) {
				return true;
			}
		}
		return false;
	}

	private static void addUnique(List<Object> list, Object val) {
		if (!containsFeel(list, val)) {
			list.add(val);
		}
	}
}
