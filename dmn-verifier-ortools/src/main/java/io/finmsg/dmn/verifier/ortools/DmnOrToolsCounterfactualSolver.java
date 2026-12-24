package io.finmsg.dmn.verifier.ortools;

import com.google.ortools.sat.BoolVar;
import com.google.ortools.sat.CpModel;
import com.google.ortools.sat.CpSolver;
import com.google.ortools.sat.CpSolverStatus;
import com.google.ortools.sat.IntVar;
import com.google.ortools.sat.LinearExpr;
import com.google.ortools.sat.LinearExprBuilder;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.diff.DmnPolicyDiff;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher.CounterfactualResult;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher.FieldChange;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher.SolverStatus;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher.Status;
import io.finmsg.dmn.compiler.fixture.DmnValueCodec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Optimal CP-SAT counterfactual solver ({@code OR-02} / ADR-0030).
 *
 * <p>
 * Finds the lexicographically minimal (fewest changed fields, then closest cell
 * distance) runtime-confirmed counterfactual input assignment across single- or
 * multi-decision DRGs while strictly honoring {@code immutableFields}.
 */
public final class DmnOrToolsCounterfactualSolver {

	public CounterfactualResult solve(DmnCompiledModel compiled, Map<String, Object> baseInputs, String targetDecision,
			Object desiredOutput, Set<String> immutableFields, DmnVerifierOptions options) {
		Objects.requireNonNull(compiled, "compiled");
		Objects.requireNonNull(options, "options");
		Set<String> immutable = immutableFields == null ? Set.of() : immutableFields;
		Map<String, Object> baseline = baseInputs == null ? Map.of() : new LinkedHashMap<>(baseInputs);

		if (targetDecision == null || !compiled.decisionSlots().containsKey(targetDecision)) {
			return new CounterfactualResult(Status.UNSUPPORTED_TARGET, targetDecision, null, desiredOutput, List.of(),
					null, 0, "Unknown decision '" + targetDecision + "'.");
		}

		Object baseOut = compiled.evaluateDecision(targetDecision, baseline);
		if (DmnPolicyDiff.feelEquals(baseOut, desiredOutput)) {
			return new CounterfactualResult(Status.ALREADY_SATISFIED, SolverStatus.OPTIMAL, targetDecision, baseOut,
					desiredOutput, List.of(), baseline, 1,
					"Baseline inputs already produce desired output on '" + targetDecision + "'.");
		}

		Map<String, Object> extraDec = new LinkedHashMap<>();
		if (desiredOutput != null) {
			extraDec.put(targetDecision, desiredOutput);
		}
		DrgCpSatEncoder.EncodedDrg drg = DrgCpSatEncoder.encode(compiled, baseline, extraDec);
		if (!drg.isSupported()) {
			return new CounterfactualResult(Status.UNSUPPORTED_TARGET, targetDecision, baseOut, desiredOutput,
					List.of(), null, 1,
					"CP-SAT counterfactual unsupported: " + String.join("; ", drg.unsupportedReasons()));
		}

		Integer targetSlot = compiled.decisionSlots().get(targetDecision);
		IntVar targetVar = drg.slotVars().get(targetSlot);
		List<ColumnDomainEncoder.Cell> targetCells = drg.slotCells().get(targetSlot);
		CpModel cp = drg.model();

		if (desiredOutput == null) {
			cp.addEquality(drg.decisionNoMatchVars().get(targetDecision), 1);
		} else {
			int desiredCellIdx = DrgCpSatEncoder.findCellIndex(targetCells, desiredOutput);
			if (desiredCellIdx < 0) {
				return new CounterfactualResult(Status.NOT_FOUND_WITHIN_BUDGET, SolverStatus.INFEASIBLE, targetDecision,
						baseOut, desiredOutput, List.of(), null, 1,
						"Desired output is not producible by any rule in '" + targetDecision + "'.");
			}
			cp.addEquality(drg.decisionNoMatchVars().get(targetDecision), 0);
			cp.addEquality(targetVar, desiredCellIdx);
		}

		// Encode immutability constraints + L0 (fewest changed fields) + L1 (closest
		// cell) objective
		LinearExprBuilder objective = LinearExpr.newBuilder();
		for (var entry : compiled.inputSlots().entrySet()) {
			String field = entry.getKey();
			int slot = entry.getValue();
			IntVar var = drg.slotVars().get(slot);
			List<ColumnDomainEncoder.Cell> cells = drg.slotCells().get(slot);
			Object baseVal = baseline.get(field);
			int baseIdx = baseVal != null ? DrgCpSatEncoder.findCellIndex(cells, baseVal) : -1;

			if (immutable.contains(field)) {
				if (baseIdx < 0) {
					return new CounterfactualResult(Status.NOT_FOUND_WITHIN_BUDGET, SolverStatus.UNSUPPORTED,
							targetDecision, baseOut, desiredOutput, List.of(), null, 0, "Immutable field '" + field
									+ "' has a null or unencoded baseline value and cannot be changed or encoded in CP-SAT.");
				}
				cp.addEquality(var, baseIdx);
				continue;
			}
			if (baseIdx >= 0) {
				BoolVar changed = cp.newBoolVar("chg_" + slot);
				cp.addDifferent(var, baseIdx).onlyEnforceIf(changed);
				cp.addEquality(var, baseIdx).onlyEnforceIf(changed.not());
				objective.addTerm(changed, 10_000L);

				// Secondary objective: prefer minimal cell distance from baseline
				IntVar dist = cp.newIntVar(0, cells.size(), "dist_" + slot);
				cp.addGreaterOrEqual(dist, LinearExpr.newBuilder().add(var).add(-baseIdx));
				cp.addGreaterOrEqual(dist, LinearExpr.newBuilder().addTerm(var, -1).add(baseIdx));
				objective.add(dist);
			}
		}
		cp.minimize(objective);

		CpSolver solver = new CpSolver();
		solver.getParameters().setMaxTimeInSeconds(options.timeoutSeconds());
		solver.getParameters().setNumWorkers(1);
		solver.getParameters().setRandomSeed(options.randomSeed());

		CpSolverStatus status = solver.solve(cp);
		if (status != CpSolverStatus.OPTIMAL && status != CpSolverStatus.FEASIBLE) {
			SolverStatus ss = status == CpSolverStatus.INFEASIBLE ? SolverStatus.INFEASIBLE : SolverStatus.TIMEOUT;
			String reason = status == CpSolverStatus.INFEASIBLE
					? "CP-SAT proved no counterfactual exists within the modeled domain while respecting immutable fields."
					: "CP-SAT solver did not finish within timeout (" + options.timeoutSeconds() + "s): " + status;
			return new CounterfactualResult(Status.NOT_FOUND_WITHIN_BUDGET, ss, targetDecision, baseOut, desiredOutput,
					List.of(), null, 1, reason);
		}

		Map<String, Object> candidate = new LinkedHashMap<>(baseline);
		List<FieldChange> changes = new ArrayList<>();
		for (var entry : compiled.inputSlots().entrySet()) {
			String field = entry.getKey();
			int slot = entry.getValue();
			int cellIdx = (int) solver.value(drg.slotVars().get(slot));
			Object newVal = drg.slotCells().get(slot).get(cellIdx).witnessValue();
			Object oldVal = baseline.get(field);
			candidate.put(field, newVal);
			if (!DmnPolicyDiff.feelEquals(oldVal, newVal)) {
				changes.add(new FieldChange(field, oldVal, newVal));
			}
		}

		// Self-verify against DmnRuntime
		Object actual = compiled.evaluateDecision(targetDecision, candidate);
		SolverStatus solverStatus = status == CpSolverStatus.OPTIMAL ? SolverStatus.OPTIMAL : SolverStatus.FEASIBLE;
		if (!DmnPolicyDiff.feelEquals(actual, desiredOutput)) {
			return new CounterfactualResult(Status.NOT_FOUND_WITHIN_BUDGET, SolverStatus.UNSUPPORTED, targetDecision,
					baseOut, desiredOutput, List.of(), null, 2,
					"CP-SAT candidate did not match DmnRuntime evaluation (got " + DmnValueCodec.canonicalString(actual)
							+ ").");
		}

		String summary = (solverStatus == SolverStatus.OPTIMAL ? "CP-SAT optimal " : "CP-SAT feasible ")
				+ changes.size() + "-field counterfactual on '" + targetDecision + "'.";
		return new CounterfactualResult(Status.COUNTERFACTUAL_FOUND, solverStatus, targetDecision, baseOut,
				desiredOutput, List.copyOf(changes), Collections.unmodifiableMap(candidate), 2, summary);
	}
}
