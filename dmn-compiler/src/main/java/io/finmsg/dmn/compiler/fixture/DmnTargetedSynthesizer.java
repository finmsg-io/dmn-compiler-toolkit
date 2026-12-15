package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.cli.DmnScenarioSynthesizer;
import io.finmsg.dmn.compiler.diff.DmnPolicyDiff;
import io.finmsg.dmn.ir.RuntimeHitPolicy;
import java.util.*;

/**
 * Target-selected &amp; coverage-guided scenario synthesizer plus hit-policy
 * overlap explainer ({@code R16-20}).
 */
public final class DmnTargetedSynthesizer {

	public enum SynthesisStatus {
		RUNTIME_CONFIRMED, INFEASIBLE, UNSUPPORTED_TARGET, NOT_FOUND_WITHIN_BUDGET
	}

	public record TargetResult(SynthesisStatus status, String targetDecision, Integer targetRuleIndex,
			Object targetOutputValue, int evaluatedCandidates, String explanation,
			DmnScenarioSynthesizer.SynthesizedScenario witness) {
	}

	public record OverlapExplanation(String decisionName, String hitPolicy, List<Integer> matchedRuleIds,
			List<Integer> selectedRuleIds, Map<String, Object> witnessInputs, String explanation) {
	}

	private DmnTargetedSynthesizer() {
	}

	/**
	 * Searches for a runtime-confirmed witness matching a specific
	 * {@code targetDecision} and optional {@code targetRuleIndex} or
	 * {@code targetOutputValue}. Never claims infeasibility on a bounded miss.
	 */
	public static TargetResult synthesizeTarget(DmnSource source, DmnModelResolver resolver, String targetDecision,
			Integer targetRuleIndex, Object targetOutputValue) {
		DmnCompilationResult compiled = new DmnCompiler().compile(source, resolver, DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			return new TargetResult(SynthesisStatus.UNSUPPORTED_TARGET, targetDecision, targetRuleIndex,
					targetOutputValue, 0, "Model failed to compile: " + compiled.diagnostics(), null);
		}
		DmnCompiledModel model = compiled.compiledModel().orElseThrow();
		if (targetDecision == null || !model.decisionSlots().containsKey(targetDecision)) {
			return new TargetResult(SynthesisStatus.UNSUPPORTED_TARGET, targetDecision, targetRuleIndex,
					targetOutputValue, 0,
					"Unknown decision '" + targetDecision + "'. Available: " + model.decisionSlots().keySet(), null);
		}

		DmnScenarioSynthesizer.SynthesisReport report = new DmnScenarioSynthesizer().synthesize(source, resolver);
		int evaluated = 0;
		for (DmnScenarioSynthesizer.SynthesizedScenario sc : report.scenarios()) {
			if (!targetDecision.equals(sc.targetDecision())) {
				continue;
			}
			evaluated++;
			DmnNamedTracedResult traced = model.evaluateWithTrace(sc.inputs());
			Optional<DmnNamedDecisionTrace> dt = traced.decision(targetDecision);
			boolean ruleOk = targetRuleIndex == null
					|| (dt.isPresent() && dt.get().selectedRuleIds().contains(targetRuleIndex));
			boolean outputOk = targetOutputValue == null
					|| DmnPolicyDiff.feelEquals(traced.outputs().get(targetDecision), targetOutputValue);
			if (ruleOk && outputOk) {
				return new TargetResult(SynthesisStatus.RUNTIME_CONFIRMED, targetDecision, targetRuleIndex,
						targetOutputValue, evaluated,
						"Runtime-confirmed witness '" + sc.name() + "' satisfies target on " + targetDecision + ".",
						sc);
			}
		}
		return new TargetResult(SynthesisStatus.NOT_FOUND_WITHIN_BUDGET, targetDecision, targetRuleIndex,
				targetOutputValue, evaluated, "No witness found within synthesis budget (" + evaluated
						+ " candidate(s) evaluated). A bounded miss does not prove infeasibility.",
				null);
	}

	/**
	 * Inspects synthesized witnesses to surface concrete inputs that match 2+
	 * decision-table rules and explains how {@code FIRST} vs. {@code UNIQUE}
	 * behaves on those overlapping inputs.
	 */
	public static List<OverlapExplanation> explainOverlaps(DmnSource source, DmnModelResolver resolver) {
		DmnCompilationResult compiled = new DmnCompiler().compile(source, resolver, DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			return List.of();
		}
		DmnCompiledModel model = compiled.compiledModel().orElseThrow();
		DmnScenarioSynthesizer.SynthesisReport report = new DmnScenarioSynthesizer().synthesize(source, resolver);
		List<OverlapExplanation> overlaps = new ArrayList<>();
		Set<String> seenKeys = new HashSet<>();

		for (DmnScenarioSynthesizer.SynthesizedScenario sc : report.scenarios()) {
			DmnNamedTracedResult traced;
			try {
				traced = model.evaluateWithTrace(sc.inputs());
			} catch (RuntimeException ex) {
				continue;
			}
			for (DmnNamedDecisionTrace dt : traced.decisions()) {
				if (dt.matchedRuleIds().size() >= 2) {
					String dedup = dt.decisionName() + ":" + dt.matchedRuleIds();
					if (!seenKeys.add(dedup)) {
						continue;
					}
					String hp = dt.hitPolicy().map(RuntimeHitPolicy::name).orElse("UNKNOWN");
					String explain = switch (hp) {
						case "FIRST" -> "Input matches rules " + dt.matchedRuleIds() + ". Under FIRST hit policy, rule "
								+ dt.selectedRuleIds()
								+ " wins and shadows later matching rules; switching to UNIQUE would report a conflict.";
						case "UNIQUE" -> "Input matches multiple rules " + dt.matchedRuleIds()
								+ " under UNIQUE hit policy (overlap conflict).";
						default -> "Input matches multiple rules " + dt.matchedRuleIds() + " under " + hp
								+ " hit policy (selected: " + dt.selectedRuleIds() + ").";
					};
					overlaps.add(new OverlapExplanation(dt.decisionName(), hp, dt.matchedRuleIds(),
							dt.selectedRuleIds(), sc.inputs(), explain));
				}
			}
		}
		return List.copyOf(overlaps);
	}
}
