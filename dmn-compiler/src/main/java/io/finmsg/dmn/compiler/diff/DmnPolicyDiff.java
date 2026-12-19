package io.finmsg.dmn.compiler.diff;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.DmnNamedDecisionTrace;
import io.finmsg.dmn.compiler.DmnNamedTracedResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import java.util.*;

/**
 * Bounded policy replay and comparison engine ({@code R16-08}).
 *
 * <p>
 * Compares a baseline ({@code v1}) and candidate ({@code v2}) compiled DMN
 * model over an explicit dataset using FEEL-aware value equality
 * ({@link DmnRuntime#equal(Object, Object)}), reporting output changes,
 * evaluation errors, and trace-only differences separately.
 *
 * <p>
 * <strong>Scope boundary:</strong> Unchanged replay results establish
 * equivalence <em>only</em> for the supplied dataset cases, never universal
 * policy equivalence.
 */
public final class DmnPolicyDiff {

	public enum CaseStatus {
		UNCHANGED, OUTPUT_CHANGED, TRACE_CHANGED_ONLY, ERROR
	}

	public record ReplayCase(String id, Map<String, Object> inputs) {
		public ReplayCase {
			Objects.requireNonNull(id, "id");
			inputs = inputs == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
		}
	}

	public record DecisionDelta(String decisionName, Object baselineValue, Object candidateValue, boolean outputChanged,
			boolean traceChanged, List<Integer> baselineMatchedRules, List<Integer> candidateMatchedRules,
			List<Integer> baselineSelectedRules, List<Integer> candidateSelectedRules,
			List<String> baselineDependencies, List<String> candidateDependencies) {
		public DecisionDelta {
			Objects.requireNonNull(decisionName, "decisionName");
			baselineMatchedRules = List.copyOf(baselineMatchedRules);
			candidateMatchedRules = List.copyOf(candidateMatchedRules);
			baselineSelectedRules = List.copyOf(baselineSelectedRules);
			candidateSelectedRules = List.copyOf(candidateSelectedRules);
			baselineDependencies = List.copyOf(baselineDependencies);
			candidateDependencies = List.copyOf(candidateDependencies);
		}
	}

	public record CaseResult(String caseId, CaseStatus status, Optional<String> baselineError,
			Optional<String> candidateError, List<DecisionDelta> decisionDeltas) {
		public CaseResult {
			Objects.requireNonNull(caseId, "caseId");
			Objects.requireNonNull(status, "status");
			Objects.requireNonNull(baselineError, "baselineError");
			Objects.requireNonNull(candidateError, "candidateError");
			decisionDeltas = List.copyOf(decisionDeltas);
		}
	}

	public record Report(int totalCases, int unchangedCases, int outputChangedCases, int traceChangedOnlyCases,
			int errorCases, String scopeDisclaimer, List<CaseResult> cases) {
		public Report {
			Objects.requireNonNull(scopeDisclaimer, "scopeDisclaimer");
			cases = List.copyOf(cases);
		}
	}

	private DmnPolicyDiff() {
	}

	/**
	 * Replays {@code dataset} against {@code baseline} and {@code candidate} and
	 * returns a structured, bounded comparison report.
	 */
	public static Report compare(DmnCompiledModel baseline, DmnCompiledModel candidate, List<ReplayCase> dataset) {
		Objects.requireNonNull(baseline, "baseline");
		Objects.requireNonNull(candidate, "candidate");
		Objects.requireNonNull(dataset, "dataset");

		List<CaseResult> results = new ArrayList<>(dataset.size());
		int unchanged = 0;
		int outputChanged = 0;
		int traceChangedOnly = 0;
		int errors = 0;

		Set<String> allDecisionNames = new LinkedHashSet<>();
		allDecisionNames.addAll(baseline.decisionSlots().keySet());
		allDecisionNames.addAll(candidate.decisionSlots().keySet());

		for (ReplayCase rc : dataset) {
			DmnNamedTracedResult baseRes = null;
			DmnNamedTracedResult candRes = null;
			String baseErr = null;
			String candErr = null;

			try {
				baseRes = baseline.evaluateWithTrace(rc.inputs());
			} catch (RuntimeException ex) {
				baseErr = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
			}
			try {
				candRes = candidate.evaluateWithTrace(rc.inputs());
			} catch (RuntimeException ex) {
				candErr = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
			}

			if (baseErr != null || candErr != null) {
				errors++;
				results.add(new CaseResult(rc.id(), CaseStatus.ERROR, Optional.ofNullable(baseErr),
						Optional.ofNullable(candErr), List.of()));
				continue;
			}

			boolean anyOutputChange = false;
			boolean anyTraceChange = false;
			List<DecisionDelta> deltas = new ArrayList<>();

			for (String decName : allDecisionNames) {
				boolean inBase = baseRes.outputs().containsKey(decName);
				boolean inCand = candRes.outputs().containsKey(decName);
				Object baseVal = inBase ? baseRes.outputs().get(decName) : null;
				Object candVal = inCand ? candRes.outputs().get(decName) : null;
				boolean outDiff = (inBase != inCand) || !feelEquals(baseVal, candVal);

				Optional<DmnNamedDecisionTrace> baseTrace = baseRes.decision(decName);
				Optional<DmnNamedDecisionTrace> candTrace = candRes.decision(decName);

				List<Integer> baseMatched = baseTrace.map(DmnNamedDecisionTrace::matchedRuleIds).orElse(List.of());
				List<Integer> candMatched = candTrace.map(DmnNamedDecisionTrace::matchedRuleIds).orElse(List.of());
				List<Integer> baseSelected = baseTrace.map(DmnNamedDecisionTrace::selectedRuleIds).orElse(List.of());
				List<Integer> candSelected = candTrace.map(DmnNamedDecisionTrace::selectedRuleIds).orElse(List.of());
				List<String> baseDeps = baseTrace.map(DmnNamedDecisionTrace::evaluatedDependencies).orElse(List.of());
				List<String> candDeps = candTrace.map(DmnNamedDecisionTrace::evaluatedDependencies).orElse(List.of());
				boolean baseDef = baseTrace.map(DmnNamedDecisionTrace::usedDefaultOutput).orElse(false);
				boolean candDef = candTrace.map(DmnNamedDecisionTrace::usedDefaultOutput).orElse(false);

				boolean traceDiff = !baseMatched.equals(candMatched) || !baseSelected.equals(candSelected)
						|| !baseDeps.equals(candDeps) || baseDef != candDef;

				if (outDiff) {
					anyOutputChange = true;
				}
				if (traceDiff) {
					anyTraceChange = true;
				}
				if (outDiff || traceDiff) {
					deltas.add(new DecisionDelta(decName, baseVal, candVal, outDiff, traceDiff, baseMatched,
							candMatched, baseSelected, candSelected, baseDeps, candDeps));
				}
			}

			CaseStatus status;
			if (anyOutputChange) {
				status = CaseStatus.OUTPUT_CHANGED;
				outputChanged++;
			} else if (anyTraceChange) {
				status = CaseStatus.TRACE_CHANGED_ONLY;
				traceChangedOnly++;
			} else {
				status = CaseStatus.UNCHANGED;
				unchanged++;
			}
			results.add(new CaseResult(rc.id(), status, Optional.empty(), Optional.empty(), deltas));
		}

		String disclaimer = "Bounded dataset replay: unchanged results establish equivalence only for the "
				+ dataset.size() + " supplied dataset case(s), never universal policy equivalence.";
		return new Report(dataset.size(), unchanged, outputChanged, traceChangedOnly, errors, disclaimer, results);
	}

	/**
	 * FEEL-aware equality supporting {@code null}, exact
	 * {@link java.math.BigDecimal} numeric equality (e.g., {@code 1.0 == 1.00}),
	 * temporals, lists, and contexts.
	 */
	public static boolean feelEquals(Object left, Object right) {
		if (left == null && right == null) {
			return true;
		}
		if (left == null || right == null) {
			return false;
		}
		return Boolean.TRUE.equals(DmnRuntime.equal(left, right));
	}
}
