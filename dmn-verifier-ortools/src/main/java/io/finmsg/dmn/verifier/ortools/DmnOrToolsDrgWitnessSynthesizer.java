package io.finmsg.dmn.verifier.ortools;

import com.google.ortools.sat.BoolVar;
import com.google.ortools.sat.CpSolver;
import com.google.ortools.sat.CpSolverStatus;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 100%-coverage multi-decision DRG witness synthesizer powered by OR-Tools
 * CP-SAT ({@code OR-02} / ADR-0030).
 *
 * <p>
 * Synthesizes a runtime-verified root-input witness for every reachable rule of
 * every decision table in a chained DRG, and mathematically identifies any
 * DRG-level dead/unreachable rules.
 */
public final class DmnOrToolsDrgWitnessSynthesizer {

	public record DrgRuleWitness(String decisionName, int ruleNumber, Map<String, Object> rootInputs,
			Map<String, Object> expectedOutputs) {
		public DrgRuleWitness {
			Objects.requireNonNull(decisionName, "decisionName");
			rootInputs = Collections.unmodifiableMap(new LinkedHashMap<>(rootInputs));
			expectedOutputs = Collections.unmodifiableMap(new LinkedHashMap<>(expectedOutputs));
		}
	}

	public record DrgWitnessReport(int totalRules, int coveredRules, int deadRules, double liveRuleCoveragePercent,
			List<DrgRuleWitness> witnesses, List<String> deadRuleDescriptions, List<String> unsupportedReasons) {
		public DrgWitnessReport {
			witnesses = List.copyOf(witnesses);
			deadRuleDescriptions = List.copyOf(deadRuleDescriptions);
			unsupportedReasons = List.copyOf(unsupportedReasons);
		}
	}

	public DrgWitnessReport synthesize(DmnCompiledModel compiled) {
		return synthesize(compiled, DmnVerifierOptions.defaults());
	}

	public DrgWitnessReport synthesize(DmnCompiledModel compiled, DmnVerifierOptions options) {
		Objects.requireNonNull(compiled, "compiled");
		Objects.requireNonNull(options, "options");

		DrgCpSatEncoder.EncodedDrg probe = DrgCpSatEncoder.encode(compiled, Map.of(), Map.of());
		if (!probe.isSupported()) {
			return new DrgWitnessReport(0, 0, 0, 0.0, List.of(), List.of(), probe.unsupportedReasons());
		}

		int totalRules = 0;
		int coveredRules = 0;
		int deadRules = 0;
		List<DrgRuleWitness> witnesses = new ArrayList<>();
		List<String> deadDescriptions = new ArrayList<>();

		CpSolver solver = new CpSolver();
		solver.getParameters().setMaxTimeInSeconds(options.timeoutSeconds());
		solver.getParameters().setNumWorkers(1);
		solver.getParameters().setRandomSeed(options.randomSeed());

		for (var entry : probe.decisionRuleWinVars().entrySet()) {
			String decName = entry.getKey();
			int numRules = entry.getValue().length;
			for (int r = 0; r < numRules; r++) {
				totalRules++;
				// Build a fresh DRG model per target rule so constraints stay isolated
				DrgCpSatEncoder.EncodedDrg drg = DrgCpSatEncoder.encode(compiled, Map.of(), Map.of());
				BoolVar winVar = drg.decisionRuleWinVars().get(decName)[r];
				drg.model().addEquality(winVar, 1);

				CpSolverStatus status = solver.solve(drg.model());
				if (status == CpSolverStatus.OPTIMAL || status == CpSolverStatus.FEASIBLE) {
					Map<String, Object> rootInputs = new LinkedHashMap<>();
					for (var inEntry : compiled.inputSlots().entrySet()) {
						int slot = inEntry.getValue();
						int cellIdx = (int) solver.value(drg.slotVars().get(slot));
						rootInputs.put(inEntry.getKey(), drg.slotCells().get(slot).get(cellIdx).witnessValue());
					}
					Map<String, Object> evaluated = new LinkedHashMap<>();
					for (String d : compiled.decisionSlots().keySet()) {
						evaluated.put(d, compiled.evaluateDecision(d, rootInputs));
					}
					witnesses.add(new DrgRuleWitness(decName, r + 1, rootInputs, evaluated));
					coveredRules++;
				} else if (status == CpSolverStatus.INFEASIBLE) {
					deadRules++;
					deadDescriptions.add(decName + "#rule-" + (r + 1) + " (provably unreachable in DRG)");
				}
			}
		}

		int liveRules = totalRules - deadRules;
		double coveragePct = liveRules == 0 ? 100.0 : (100.0 * coveredRules) / liveRules;
		return new DrgWitnessReport(totalRules, coveredRules, deadRules, coveragePct, witnesses, deadDescriptions,
				List.of());
	}
}
