package io.finmsg.dmn.verifier.ortools;

import com.google.ortools.Loader;
import com.google.ortools.sat.BoolVar;
import com.google.ortools.sat.CpModel;
import com.google.ortools.sat.CpSolver;
import com.google.ortools.sat.CpSolverStatus;
import com.google.ortools.sat.IntVar;
import com.google.ortools.sat.LinearExpr;
import com.google.ortools.sat.Literal;
import com.google.ortools.util.Domain;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.ir.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Formal DMN decision-table verifier powered by Google OR-Tools CP-SAT
 * (ADR-0030).
 *
 * <p>
 * Mathematically proves completeness (absence of gaps), disjointness (absence
 * of conflicting overlaps), and rule reachability (absence of dead or shadowed
 * rules) over {@link RuntimeDecisionTable}, returning concrete counterexample
 * witnesses whenever a defect is found.
 */
public final class DmnOrToolsVerifier {

	private static volatile boolean nativeLoaded = false;

	private static void ensureNativeLoaded() {
		if (!nativeLoaded) {
			synchronized (DmnOrToolsVerifier.class) {
				if (!nativeLoaded) {
					Loader.loadNativeLibraries();
					nativeLoaded = true;
				}
			}
		}
	}

	public DmnTableHealthProof verifyTable(String decisionName, RuntimeDecisionTable table, List<String> inputNames) {
		return verifyTable(decisionName, table, inputNames, DmnVerifierOptions.defaults());
	}

	public Map<String, DmnTableHealthProof> verifyModel(DmnCompiledModel compiled) {
		return verifyModel(compiled, DmnVerifierOptions.defaults());
	}

	public Map<String, DmnTableHealthProof> verifyModel(DmnCompiledModel compiled, DmnVerifierOptions options) {
		Objects.requireNonNull(compiled, "compiled");
		Objects.requireNonNull(options, "options");

		Map<Integer, String> slotNames = new LinkedHashMap<>();
		compiled.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
		compiled.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

		Map<String, DmnTableHealthProof> results = new LinkedHashMap<>();
		RuntimeModel model = compiled.optimizedModel().model();
		for (RuntimeDecision decision : model.decisions()) {
			if (decision.decisionTable().isEmpty()) {
				continue;
			}
			String decName = slotNames.getOrDefault(decision.resultSlot(), "decision_" + decision.resultSlot());
			RuntimeDecisionTable table = decision.decisionTable().get();
			List<String> colNames = new ArrayList<>(table.inputs().size());
			for (int c = 0; c < table.inputs().size(); c++) {
				RuntimeExpression expr = table.inputs().get(c).expression();
				if (expr instanceof RuntimeValueReference ref) {
					colNames.add(slotNames.getOrDefault(ref.sourceSlot(), "input_" + c));
				} else {
					colNames.add("input_" + c);
				}
			}
			results.put(decName, verifyTable(decName, table, colNames, options));
		}
		return results;
	}

	public DmnTableHealthProof verifyTable(String decisionName, RuntimeDecisionTable table, List<String> inputNames,
			DmnVerifierOptions options) {
		Objects.requireNonNull(decisionName, "decisionName");
		Objects.requireNonNull(table, "table");
		Objects.requireNonNull(inputNames, "inputNames");
		Objects.requireNonNull(options, "options");
		if (inputNames.size() != table.inputs().size()) {
			throw new IllegalArgumentException("inputNames size (" + inputNames.size() + ") must match table inputs ("
					+ table.inputs().size() + ")");
		}

		long t0 = System.nanoTime();
		int numCols = table.inputs().size();
		int numRules = table.rules().size();

		List<ColumnDomainEncoder.EncodedColumn> encodedCols = new ArrayList<>(numCols);
		List<String> unsupportedReasons = new ArrayList<>();
		for (int c = 0; c < numCols; c++) {
			List<RuntimeUnaryTests> colTests = new ArrayList<>(numRules);
			for (RuntimeDecisionTableRule rule : table.rules()) {
				colTests.add(rule.inputEntries().get(c));
			}
			var res = ColumnDomainEncoder.encodeColumn(inputNames.get(c), table.inputs().get(c), colTests);
			if (!res.isSupported()) {
				unsupportedReasons.add(res.unsupportedReason());
			} else if (res.column().allowedCellIndices().length == 0) {
				unsupportedReasons.add("Input column '" + inputNames.get(c) + "' has an empty allowedValues domain");
			} else {
				encodedCols.add(res.column());
			}
		}

		if (!unsupportedReasons.isEmpty()) {
			long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
			return new DmnTableHealthProof(decisionName, table.hitPolicy(), numRules, ProofStatus.UNSUPPORTED,
					List.of(), ProofStatus.UNSUPPORTED, List.of(), List.of(), Map.of(), unsupportedReasons, elapsedMs);
		}

		ensureNativeLoaded();

		// Precompute matching cell indices for every (rule, column)
		long[][][] ruleMatches = new long[numRules][numCols][];
		for (int r = 0; r < numRules; r++) {
			for (int c = 0; c < numCols; c++) {
				ruleMatches[r][c] = ColumnDomainEncoder.matchingCells(encodedCols.get(c).allCells(),
						table.rules().get(r).inputEntries().get(c));
			}
		}

		// 1. Completeness proof (find inputs where sum(R_r) == 0)
		List<Map<String, Object>> gapWitnesses = new ArrayList<>();
		ProofStatus completenessStatus = proveCompleteness(encodedCols, ruleMatches, options, gapWitnesses);

		// 2. Overlap proof (find inputs where >= 2 rules fire simultaneously)
		boolean runOverlap = options.checkOverlapsForAllHitPolicies() || table.hitPolicy() == RuntimeHitPolicy.UNIQUE
				|| table.hitPolicy() == RuntimeHitPolicy.ANY;
		List<OverlapWitness> overlapWitnesses = new ArrayList<>();
		ProofStatus overlapStatus = runOverlap
				? proveDisjointness(table, encodedCols, ruleMatches, options, overlapWitnesses)
				: ProofStatus.PROVED;

		// 3. Dead & shadowed rule proof
		List<DeadRuleFinding> deadRules = new ArrayList<>();
		Map<Integer, Map<String, Object>> liveWitnesses = new LinkedHashMap<>();
		proveRuleLiveness(table, encodedCols, ruleMatches, options, deadRules, liveWitnesses);

		long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
		return new DmnTableHealthProof(decisionName, table.hitPolicy(), numRules, completenessStatus, gapWitnesses,
				overlapStatus, overlapWitnesses, deadRules, liveWitnesses, List.of(), elapsedMs);
	}

	private record BaseModel(CpModel model, IntVar[] colVars, BoolVar[] ruleVars) {
	}

	private static BaseModel buildBaseModel(List<ColumnDomainEncoder.EncodedColumn> cols, long[][][] ruleMatches) {
		CpModel model = new CpModel();
		int numCols = cols.size();
		int numRules = ruleMatches.length;

		IntVar[] colVars = new IntVar[numCols];
		for (int c = 0; c < numCols; c++) {
			colVars[c] = model.newIntVarFromDomain(Domain.fromValues(cols.get(c).allowedCellIndices()), "col_" + c);
		}

		BoolVar[] ruleVars = new BoolVar[numRules];
		for (int r = 0; r < numRules; r++) {
			BoolVar rVar = model.newBoolVar("rule_" + r);
			ruleVars[r] = rVar;
			List<Literal> conjuncts = new ArrayList<>(numCols);
			boolean impossible = false;

			for (int c = 0; c < numCols; c++) {
				long[] matches = ruleMatches[r][c];
				int totalCells = cols.get(c).allCells().size();
				if (matches.length == 0) {
					impossible = true;
					break;
				}
				if (matches.length == totalCells) {
					// Wildcard or tautology on this column
					continue;
				}
				BoolVar m = model.newBoolVar("m_" + r + "_" + c);
				Domain matchDomain = Domain.fromValues(matches);
				Domain compDomain = Domain.fromValues(complement(totalCells, matches));
				model.addLinearExpressionInDomain(colVars[c], matchDomain).onlyEnforceIf(m);
				model.addLinearExpressionInDomain(colVars[c], compDomain).onlyEnforceIf(m.not());
				conjuncts.add(m);
			}

			if (impossible) {
				model.addEquality(rVar, 0);
			} else if (conjuncts.isEmpty()) {
				model.addEquality(rVar, 1);
			} else {
				// rVar <=> AND(conjuncts)
				model.addBoolAnd(conjuncts).onlyEnforceIf(rVar);
				List<Literal> negated = new ArrayList<>(conjuncts.size() + 1);
				for (Literal lit : conjuncts) {
					negated.add(lit.not());
				}
				negated.add(rVar);
				model.addBoolOr(negated);
			}
		}
		return new BaseModel(model, colVars, ruleVars);
	}

	private static ProofStatus proveCompleteness(List<ColumnDomainEncoder.EncodedColumn> cols, long[][][] ruleMatches,
			DmnVerifierOptions options, List<Map<String, Object>> gapWitnesses) {
		BaseModel base = buildBaseModel(cols, ruleMatches);
		if (base.ruleVars().length > 0) {
			base.model().addEquality(LinearExpr.sum(base.ruleVars()), 0);
		}
		CpSolver solver = configureSolver(options);

		for (int k = 0; k < options.maxGapWitnesses(); k++) {
			CpSolverStatus status = solver.solve(base.model());
			if (status == CpSolverStatus.OPTIMAL || status == CpSolverStatus.FEASIBLE) {
				gapWitnesses.add(extractWitness(cols, base.colVars(), solver));
				addNoGoodAssignmentCut(base.model(), base.colVars(), solver);
			} else if (status == CpSolverStatus.INFEASIBLE) {
				return gapWitnesses.isEmpty() ? ProofStatus.PROVED : ProofStatus.COUNTEREXAMPLE_FOUND;
			} else {
				return gapWitnesses.isEmpty() ? ProofStatus.TIMEOUT : ProofStatus.COUNTEREXAMPLE_FOUND;
			}
		}
		return ProofStatus.COUNTEREXAMPLE_FOUND;
	}

	private static ProofStatus proveDisjointness(RuntimeDecisionTable table,
			List<ColumnDomainEncoder.EncodedColumn> cols, long[][][] ruleMatches, DmnVerifierOptions options,
			List<OverlapWitness> overlapWitnesses) {
		int numRules = ruleMatches.length;
		if (numRules < 2) {
			return ProofStatus.PROVED;
		}
		BaseModel base = buildBaseModel(cols, ruleMatches);
		boolean checkDistinctOutputsOnly = table.hitPolicy() == RuntimeHitPolicy.ANY;

		if (checkDistinctOutputsOnly) {
			List<Literal> conflictPairs = new ArrayList<>();
			for (int i = 0; i < numRules; i++) {
				for (int j = i + 1; j < numRules; j++) {
					if (!outputsSyntacticallyEqual(table.rules().get(i), table.rules().get(j))) {
						BoolVar both = base.model().newBoolVar("conflict_" + i + "_" + j);
						base.model().addBoolAnd(new Literal[]{base.ruleVars()[i], base.ruleVars()[j]})
								.onlyEnforceIf(both);
						base.model().addBoolOr(new Literal[]{base.ruleVars()[i].not(), base.ruleVars()[j].not(), both});
						conflictPairs.add(both);
					}
				}
			}
			if (conflictPairs.isEmpty()) {
				return ProofStatus.PROVED;
			}
			base.model().addBoolOr(conflictPairs);
		} else {
			base.model().addGreaterOrEqual(LinearExpr.sum(base.ruleVars()), 2);
		}

		CpSolver solver = configureSolver(options);
		for (int k = 0; k < options.maxOverlapWitnesses(); k++) {
			CpSolverStatus status = solver.solve(base.model());
			if (status == CpSolverStatus.OPTIMAL || status == CpSolverStatus.FEASIBLE) {
				List<Integer> fired = new ArrayList<>();
				List<Literal> cut = new ArrayList<>();
				for (int r = 0; r < numRules; r++) {
					if (solver.booleanValue(base.ruleVars()[r])) {
						fired.add(r + 1);
						cut.add(base.ruleVars()[r].not());
					}
				}
				overlapWitnesses.add(new OverlapWitness(fired, extractWitness(cols, base.colVars(), solver)));
				// Exclude this exact set of firing rules to discover additional distinct
				// overlaps
				base.model().addBoolOr(cut);
			} else if (status == CpSolverStatus.INFEASIBLE) {
				return overlapWitnesses.isEmpty() ? ProofStatus.PROVED : ProofStatus.COUNTEREXAMPLE_FOUND;
			} else {
				return overlapWitnesses.isEmpty() ? ProofStatus.TIMEOUT : ProofStatus.COUNTEREXAMPLE_FOUND;
			}
		}
		return ProofStatus.COUNTEREXAMPLE_FOUND;
	}

	private static void proveRuleLiveness(RuntimeDecisionTable table, List<ColumnDomainEncoder.EncodedColumn> cols,
			long[][][] ruleMatches, DmnVerifierOptions options, List<DeadRuleFinding> deadRules,
			Map<Integer, Map<String, Object>> liveWitnesses) {
		int numRules = ruleMatches.length;
		boolean checkShadowing = table.hitPolicy() == RuntimeHitPolicy.FIRST
				|| table.hitPolicy() == RuntimeHitPolicy.UNIQUE;
		CpSolver solver = configureSolver(options);

		for (int r = 0; r < numRules; r++) {
			// Step A: check intrinsic reachability (R_r == 1)
			BaseModel intrinsic = buildBaseModel(cols, ruleMatches);
			intrinsic.model().addEquality(intrinsic.ruleVars()[r], 1);
			CpSolverStatus sIntrinsic = solver.solve(intrinsic.model());
			if (sIntrinsic == CpSolverStatus.INFEASIBLE) {
				deadRules.add(new DeadRuleFinding(r + 1, DeadRuleFinding.Kind.UNREACHABLE, List.of()));
				continue;
			}

			// Step B: for FIRST / UNIQUE, check if preceding rules completely shadow rule r
			if (checkShadowing && r > 0) {
				BaseModel shadowed = buildBaseModel(cols, ruleMatches);
				shadowed.model().addEquality(shadowed.ruleVars()[r], 1);
				for (int prev = 0; prev < r; prev++) {
					shadowed.model().addEquality(shadowed.ruleVars()[prev], 0);
				}
				CpSolverStatus sShadow = solver.solve(shadowed.model());
				if (sShadow == CpSolverStatus.INFEASIBLE) {
					List<Integer> predecessors = new ArrayList<>();
					for (int prev = 0; prev < r; prev++) {
						// Check if predecessor actually overlaps rule r
						BaseModel pair = buildBaseModel(cols, ruleMatches);
						pair.model().addEquality(pair.ruleVars()[prev], 1);
						pair.model().addEquality(pair.ruleVars()[r], 1);
						CpSolverStatus sPair = solver.solve(pair.model());
						if (sPair == CpSolverStatus.OPTIMAL || sPair == CpSolverStatus.FEASIBLE) {
							predecessors.add(prev + 1);
						}
					}
					deadRules.add(new DeadRuleFinding(r + 1, DeadRuleFinding.Kind.SHADOWED, predecessors));
					continue;
				}
				if (sShadow == CpSolverStatus.OPTIMAL || sShadow == CpSolverStatus.FEASIBLE) {
					liveWitnesses.put(r + 1, extractWitness(cols, shadowed.colVars(), solver));
					continue;
				}
			}

			if (sIntrinsic == CpSolverStatus.OPTIMAL || sIntrinsic == CpSolverStatus.FEASIBLE) {
				liveWitnesses.put(r + 1, extractWitness(cols, intrinsic.colVars(), solver));
			}
		}
	}

	private static boolean outputsSyntacticallyEqual(RuntimeDecisionTableRule a, RuntimeDecisionTableRule b) {
		return a.outputEntries().equals(b.outputEntries());
	}

	private static void addNoGoodAssignmentCut(CpModel model, IntVar[] vars, CpSolver solver) {
		List<Literal> diffs = new ArrayList<>(vars.length);
		for (int i = 0; i < vars.length; i++) {
			long val = solver.value(vars[i]);
			BoolVar neq = model.newBoolVar("neq_" + i + "_" + val + "_" + System.nanoTime());
			model.addDifferent(vars[i], val).onlyEnforceIf(neq);
			model.addEquality(vars[i], val).onlyEnforceIf(neq.not());
			diffs.add(neq);
		}
		model.addBoolOr(diffs);
	}

	private static Map<String, Object> extractWitness(List<ColumnDomainEncoder.EncodedColumn> cols, IntVar[] colVars,
			CpSolver solver) {
		Map<String, Object> witness = new LinkedHashMap<>();
		for (int c = 0; c < cols.size(); c++) {
			int cellIdx = (int) solver.value(colVars[c]);
			witness.put(cols.get(c).name(), cols.get(c).allCells().get(cellIdx).witnessValue());
		}
		return witness;
	}

	private static CpSolver configureSolver(DmnVerifierOptions options) {
		CpSolver solver = new CpSolver();
		solver.getParameters().setMaxTimeInSeconds(options.timeoutSeconds());
		solver.getParameters().setNumWorkers(1);
		solver.getParameters().setRandomSeed(options.randomSeed());
		return solver;
	}

	private static long[] complement(int totalCells, long[] included) {
		boolean[] mask = new boolean[totalCells];
		for (long v : included) {
			mask[(int) v] = true;
		}
		long[] comp = new long[totalCells - included.length];
		int idx = 0;
		for (int i = 0; i < totalCells; i++) {
			if (!mask[i]) {
				comp[idx++] = i;
			}
		}
		return comp;
	}
}
