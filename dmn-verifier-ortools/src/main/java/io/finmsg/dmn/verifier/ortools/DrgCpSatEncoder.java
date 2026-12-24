package io.finmsg.dmn.verifier.ortools;

import com.google.ortools.sat.BoolVar;
import com.google.ortools.sat.CpModel;
import com.google.ortools.sat.IntVar;
import com.google.ortools.sat.Literal;
import com.google.ortools.util.Domain;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.ir.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Encodes a multi-decision DRG of {@link RuntimeDecisionTable} nodes into a
 * single OR-Tools CP-SAT {@link CpModel} using exact coordinate-compression
 * domains (ADR-0030).
 */
final class DrgCpSatEncoder {

	record EncodedDrg(CpModel model, Map<Integer, String> slotNames, Map<String, Integer> inputSlots,
			Map<String, Integer> decisionSlots, Map<Integer, List<ColumnDomainEncoder.Cell>> slotCells,
			Map<Integer, IntVar> slotVars, Map<String, BoolVar[]> decisionRuleMatchVars,
			Map<String, BoolVar[]> decisionRuleWinVars, Map<String, BoolVar> decisionNoMatchVars,
			List<String> unsupportedReasons) {
		boolean isSupported() {
			return unsupportedReasons.isEmpty();
		}
	}

	private DrgCpSatEncoder() {
	}

	static EncodedDrg encode(DmnCompiledModel compiled, Map<String, Object> extraInputValues,
			Map<String, Object> extraDecisionValues) {
		RuntimeModel model = compiled.optimizedModel().model();
		Map<Integer, String> slotNames = new LinkedHashMap<>();
		compiled.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
		compiled.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

		Map<Integer, RuntimeTypeKind> slotKinds = new LinkedHashMap<>();
		for (RuntimeInput in : model.inputs()) {
			slotKinds.put(in.valueSlot(), in.type().kind());
		}
		for (RuntimeDecision dec : model.decisions()) {
			slotKinds.put(dec.resultSlot(), dec.type().kind());
		}

		List<String> unsupported = new ArrayList<>();
		Map<Integer, List<RuntimeUnaryTests>> testsBySlot = new LinkedHashMap<>();
		Map<Integer, List<Object>> extraValuesBySlot = new LinkedHashMap<>();
		Map<Integer, Optional<RuntimeUnaryTests>> allowedBySlot = new LinkedHashMap<>();
		for (Integer slot : slotKinds.keySet()) {
			testsBySlot.put(slot, new ArrayList<>());
			extraValuesBySlot.put(slot, new ArrayList<>());
			allowedBySlot.put(slot, Optional.empty());
		}

		// Record extra baseline/target values so they are exact cells in their slot
		// domains
		if (extraInputValues != null) {
			for (var e : extraInputValues.entrySet()) {
				Integer slot = compiled.inputSlots().get(e.getKey());
				if (slot != null && e.getValue() != null) {
					extraValuesBySlot.get(slot).add(e.getValue());
				}
			}
		}
		if (extraDecisionValues != null) {
			for (var e : extraDecisionValues.entrySet()) {
				Integer slot = compiled.decisionSlots().get(e.getKey());
				if (slot != null && e.getValue() != null) {
					extraValuesBySlot.get(slot).add(e.getValue());
				}
			}
		}

		// Inspect all decision tables in the DRG
		List<RuntimeDecision> tableDecisions = new ArrayList<>();
		for (RuntimeDecision dec : model.decisions()) {
			String decName = slotNames.getOrDefault(dec.resultSlot(), "decision_" + dec.resultSlot());
			if (dec.decisionTable().isEmpty()) {
				unsupported.add("Decision '" + decName + "' is not a decision table");
				continue;
			}
			RuntimeDecisionTable table = dec.decisionTable().get();
			if (table.outputs().size() != 1) {
				unsupported.add("Decision '" + decName + "' has multi-output table (" + table.outputs().size() + ")");
				continue;
			}
			if (table.hitPolicy() == RuntimeHitPolicy.COLLECT) {
				unsupported.add("Decision '" + decName + "' uses COLLECT hit policy (outside DRG CP-SAT encoding)");
				continue;
			}
			RuntimeTypeKind outKind = dec.type().kind();
			if (!isSupportedKind(outKind)) {
				unsupported.add("Decision '" + decName + "' has unsupported output type " + outKind);
				continue;
			}
			boolean tableOk = true;
			for (int c = 0; c < table.inputs().size(); c++) {
				RuntimeDecisionTableInput col = table.inputs().get(c);
				if (!(col.expression() instanceof RuntimeValueReference ref)) {
					unsupported.add("Decision '" + decName + "' column " + c + " is not a direct slot reference");
					tableOk = false;
					continue;
				}
				int srcSlot = ref.sourceSlot();
				RuntimeTypeKind colKind = slotKinds.getOrDefault(srcSlot, col.type().kind());
				if (!isSupportedKind(colKind)) {
					unsupported.add("Decision '" + decName + "' column '" + slotNames.get(srcSlot)
							+ "' has unsupported type " + colKind);
					tableOk = false;
					continue;
				}
				List<RuntimeUnaryTests> colTests = new ArrayList<>(table.rules().size());
				for (RuntimeDecisionTableRule rule : table.rules()) {
					colTests.add(rule.inputEntries().get(c));
				}
				var check = ColumnDomainEncoder.encodeColumn(slotNames.getOrDefault(srcSlot, "slot_" + srcSlot), col,
						colTests);
				if (!check.isSupported()) {
					unsupported.add(check.unsupportedReason());
					tableOk = false;
					continue;
				}
				testsBySlot.get(srcSlot).addAll(colTests);
				if (col.allowedValues().isPresent() && allowedBySlot.get(srcSlot).isEmpty()) {
					allowedBySlot.put(srcSlot, col.allowedValues());
				}
			}
			for (RuntimeDecisionTableRule rule : table.rules()) {
				Optional<Object> outVal = extractConstantValue(rule.outputEntries().get(0), outKind);
				if (outVal.isEmpty()) {
					unsupported.add("Decision '" + decName + "' rule " + (rule.ruleIndex() + 1)
							+ " has non-constant output expression");
					tableOk = false;
				} else {
					extraValuesBySlot.get(dec.resultSlot()).add(outVal.get());
				}
			}
			Optional<RuntimeExpression> defOut = table.outputs().get(0).defaultValue();
			if (defOut.isPresent()) {
				extractConstantValue(defOut.get(), outKind)
						.ifPresent(v -> extraValuesBySlot.get(dec.resultSlot()).add(v));
			}
			if (tableOk) {
				tableDecisions.add(dec);
			}
		}

		if (!unsupported.isEmpty()) {
			return new EncodedDrg(null, slotNames, compiled.inputSlots(), compiled.decisionSlots(), Map.of(), Map.of(),
					Map.of(), Map.of(), Map.of(), unsupported);
		}

		DmnOrToolsVerifier.ensureNativeLoaded();
		CpModel cp = new CpModel();
		Map<Integer, List<ColumnDomainEncoder.Cell>> slotCells = new LinkedHashMap<>();
		Map<Integer, IntVar> slotVars = new LinkedHashMap<>();

		for (var entry : slotKinds.entrySet()) {
			int slot = entry.getKey();
			RuntimeTypeKind kind = entry.getValue();
			if (!isSupportedKind(kind)) {
				continue;
			}
			List<ColumnDomainEncoder.Cell> cells = buildSlotCells(kind, testsBySlot.get(slot),
					extraValuesBySlot.get(slot), allowedBySlot.get(slot));
			long[] allowed;
			if (allowedBySlot.get(slot).isPresent()) {
				allowed = ColumnDomainEncoder.matchingCells(cells, allowedBySlot.get(slot).get());
			} else {
				allowed = new long[cells.size()];
				for (int i = 0; i < cells.size(); i++) {
					allowed[i] = i;
				}
			}
			slotCells.put(slot, cells);
			slotVars.put(slot, cp.newIntVarFromDomain(Domain.fromValues(allowed), "slot_" + slot));
		}

		Map<String, BoolVar[]> decisionRuleMatchVars = new LinkedHashMap<>();
		Map<String, BoolVar[]> decisionRuleWinVars = new LinkedHashMap<>();
		Map<String, BoolVar> decisionNoMatchVars = new LinkedHashMap<>();

		for (RuntimeDecision dec : tableDecisions) {
			String decName = slotNames.getOrDefault(dec.resultSlot(), "decision_" + dec.resultSlot());
			RuntimeDecisionTable table = dec.decisionTable().get();
			int numRules = table.rules().size();
			BoolVar[] matchVars = new BoolVar[numRules];
			BoolVar[] winVars = new BoolVar[numRules];

			for (int r = 0; r < numRules; r++) {
				RuntimeDecisionTableRule rule = table.rules().get(r);
				BoolVar mVar = cp.newBoolVar("m_" + dec.resultSlot() + "_" + r);
				matchVars[r] = mVar;
				List<Literal> conjuncts = new ArrayList<>();
				boolean impossible = false;

				for (int c = 0; c < table.inputs().size(); c++) {
					int srcSlot = ((RuntimeValueReference) table.inputs().get(c).expression()).sourceSlot();
					List<ColumnDomainEncoder.Cell> cells = slotCells.get(srcSlot);
					long[] matched = ColumnDomainEncoder.matchingCells(cells, rule.inputEntries().get(c));
					if (matched.length == 0) {
						impossible = true;
						break;
					}
					if (matched.length == cells.size()) {
						continue;
					}
					BoolVar cellMatch = cp.newBoolVar("cm_" + dec.resultSlot() + "_" + r + "_" + c);
					cp.addLinearExpressionInDomain(slotVars.get(srcSlot), Domain.fromValues(matched))
							.onlyEnforceIf(cellMatch);
					cp.addLinearExpressionInDomain(slotVars.get(srcSlot),
							Domain.fromValues(complement(cells.size(), matched))).onlyEnforceIf(cellMatch.not());
					conjuncts.add(cellMatch);
				}

				if (impossible) {
					cp.addEquality(mVar, 0);
				} else if (conjuncts.isEmpty()) {
					cp.addEquality(mVar, 1);
				} else {
					cp.addBoolAnd(conjuncts).onlyEnforceIf(mVar);
					List<Literal> clause = new ArrayList<>(conjuncts.size() + 1);
					for (Literal lit : conjuncts) {
						clause.add(lit.not());
					}
					clause.add(mVar);
					cp.addBoolOr(clause);
				}
			}

			// Encode winning rule according to rule order (FIRST / UNIQUE / ANY)
			List<ColumnDomainEncoder.Cell> outCells = slotCells.get(dec.resultSlot());
			IntVar outVar = slotVars.get(dec.resultSlot());
			RuntimeTypeKind outKind = dec.type().kind();

			for (int r = 0; r < numRules; r++) {
				BoolVar wVar = cp.newBoolVar("w_" + dec.resultSlot() + "_" + r);
				winVars[r] = wVar;
				List<Literal> winConjuncts = new ArrayList<>(r + 1);
				winConjuncts.add(matchVars[r]);
				for (int prev = 0; prev < r; prev++) {
					winConjuncts.add(matchVars[prev].not());
				}
				cp.addBoolAnd(winConjuncts).onlyEnforceIf(wVar);
				List<Literal> clause = new ArrayList<>(winConjuncts.size() + 1);
				for (Literal lit : winConjuncts) {
					clause.add(lit.not());
				}
				clause.add(wVar);
				cp.addBoolOr(clause);

				// If rule r wins, constrain decision output slot to rule r's constant output
				Object outVal = extractConstantValue(table.rules().get(r).outputEntries().get(0), outKind)
						.orElseThrow();
				int outIdx = findCellIndex(outCells, outVal);
				cp.addEquality(outVar, outIdx).onlyEnforceIf(wVar);
			}

			BoolVar noMatch = cp.newBoolVar("nomatch_" + dec.resultSlot());
			List<Literal> allNotMatch = new ArrayList<>(numRules);
			for (int r = 0; r < numRules; r++) {
				allNotMatch.add(matchVars[r].not());
			}
			if (allNotMatch.isEmpty()) {
				cp.addEquality(noMatch, 1);
			} else {
				cp.addBoolAnd(allNotMatch).onlyEnforceIf(noMatch);
				List<Literal> clause = new ArrayList<>(numRules + 1);
				for (int r = 0; r < numRules; r++) {
					clause.add(matchVars[r]);
				}
				clause.add(noMatch);
				cp.addBoolOr(clause);
			}
			Optional<RuntimeExpression> defOut = table.outputs().get(0).defaultValue();
			if (defOut.isPresent()) {
				Optional<Object> defVal = extractConstantValue(defOut.get(), outKind);
				if (defVal.isPresent()) {
					int defIdx = findCellIndex(outCells, defVal.get());
					cp.addEquality(outVar, defIdx).onlyEnforceIf(noMatch);
				}
			}

			decisionRuleMatchVars.put(decName, matchVars);
			decisionRuleWinVars.put(decName, winVars);
			decisionNoMatchVars.put(decName, noMatch);
		}

		return new EncodedDrg(cp, slotNames, compiled.inputSlots(), compiled.decisionSlots(), slotCells, slotVars,
				decisionRuleMatchVars, decisionRuleWinVars, decisionNoMatchVars, List.of());
	}

	static int findCellIndex(List<ColumnDomainEncoder.Cell> cells, Object value) {
		for (int i = 0; i < cells.size(); i++) {
			ColumnDomainEncoder.Cell cell = cells.get(i);
			if (value instanceof BigDecimal bd && cell instanceof ColumnDomainEncoder.NumericPoint np
					&& np.value().compareTo(bd) == 0) {
				return i;
			}
			if (value instanceof Boolean b && cell instanceof ColumnDomainEncoder.BooleanCell bc && bc.value() == b) {
				return i;
			}
			if (value instanceof String s && cell instanceof ColumnDomainEncoder.StringCell sc
					&& sc.value().equals(s)) {
				return i;
			}
		}
		// Fallback for unreferenced string matching OtherStringCell
		for (int i = 0; i < cells.size(); i++) {
			if (cells.get(i) instanceof ColumnDomainEncoder.OtherStringCell) {
				return i;
			}
		}
		return -1;
	}

	private static List<ColumnDomainEncoder.Cell> buildSlotCells(RuntimeTypeKind kind, List<RuntimeUnaryTests> tests,
			List<Object> extraValues, Optional<RuntimeUnaryTests> allowedValues) {
		List<RuntimeUnaryTests> allTests = new ArrayList<>(tests);
		allowedValues.ifPresent(allTests::add);
		if (kind == RuntimeTypeKind.BOOLEAN) {
			return List.of(new ColumnDomainEncoder.BooleanCell(false), new ColumnDomainEncoder.BooleanCell(true));
		}
		if (kind == RuntimeTypeKind.NUMBER) {
			TreeSet<BigDecimal> bps = new TreeSet<>(BigDecimal::compareTo);
			for (RuntimeUnaryTests uts : allTests) {
				if (uts.wildcard()) {
					continue;
				}
				for (RuntimeUnaryTest ut : uts.tests()) {
					if (ut instanceof RuntimeComparisonUnaryTest cmp) {
						extractNumber(cmp.endpoint()).ifPresent(bps::add);
					} else if (ut instanceof RuntimeRangeUnaryTest rt) {
						rt.range().lower().flatMap(DrgCpSatEncoder::extractNumber).ifPresent(bps::add);
						rt.range().upper().flatMap(DrgCpSatEncoder::extractNumber).ifPresent(bps::add);
					} else if (ut instanceof RuntimeExpressionUnaryTest et) {
						extractNumber(et.expression()).ifPresent(bps::add);
					}
				}
			}
			for (Object v : extraValues) {
				if (v instanceof BigDecimal bd) {
					bps.add(bd);
				} else if (v instanceof Number n) {
					bps.add(new BigDecimal(n.toString()));
				}
			}
			if (bps.isEmpty()) {
				return List.of(new ColumnDomainEncoder.NumericOpenInterval(null, null));
			}
			List<BigDecimal> sorted = new ArrayList<>(bps);
			List<ColumnDomainEncoder.Cell> cells = new ArrayList<>(2 * sorted.size() + 1);
			cells.add(new ColumnDomainEncoder.NumericOpenInterval(null, sorted.get(0)));
			for (int i = 0; i < sorted.size(); i++) {
				cells.add(new ColumnDomainEncoder.NumericPoint(sorted.get(i)));
				BigDecimal next = (i + 1 < sorted.size()) ? sorted.get(i + 1) : null;
				cells.add(new ColumnDomainEncoder.NumericOpenInterval(sorted.get(i), next));
			}
			return cells;
		}
		// STRING
		Set<String> strs = new LinkedHashSet<>();
		for (RuntimeUnaryTests uts : allTests) {
			if (uts.wildcard()) {
				continue;
			}
			for (RuntimeUnaryTest ut : uts.tests()) {
				if (ut instanceof RuntimeComparisonUnaryTest cmp && cmp.endpoint() instanceof RuntimeConstant rc
						&& rc.kind() == RuntimeConstantKind.STRING) {
					strs.add(rc.value());
				} else if (ut instanceof RuntimeExpressionUnaryTest et && et.expression() instanceof RuntimeConstant rc
						&& rc.kind() == RuntimeConstantKind.STRING) {
					strs.add(rc.value());
				}
			}
		}
		for (Object v : extraValues) {
			if (v instanceof String s) {
				strs.add(s);
			}
		}
		List<ColumnDomainEncoder.Cell> cells = new ArrayList<>(strs.size() + 1);
		for (String s : strs) {
			cells.add(new ColumnDomainEncoder.StringCell(s));
		}
		cells.add(new ColumnDomainEncoder.OtherStringCell());
		return cells;
	}

	private static boolean isSupportedKind(RuntimeTypeKind kind) {
		return kind == RuntimeTypeKind.NUMBER || kind == RuntimeTypeKind.BOOLEAN || kind == RuntimeTypeKind.STRING;
	}

	private static Optional<Object> extractConstantValue(RuntimeExpression expr, RuntimeTypeKind kind) {
		return switch (kind) {
			case NUMBER -> extractNumber(expr).map(v -> v);
			case BOOLEAN -> (expr instanceof RuntimeConstant c && c.kind() == RuntimeConstantKind.BOOLEAN)
					? Optional.of(Boolean.parseBoolean(c.value()))
					: Optional.empty();
			case STRING -> (expr instanceof RuntimeConstant c && c.kind() == RuntimeConstantKind.STRING)
					? Optional.of(c.value())
					: Optional.empty();
			default -> Optional.empty();
		};
	}

	private static Optional<BigDecimal> extractNumber(RuntimeExpression expr) {
		if (expr instanceof RuntimeConstant c && c.kind() == RuntimeConstantKind.NUMBER) {
			try {
				return Optional.of(new BigDecimal(c.value()));
			} catch (NumberFormatException ex) {
				return Optional.empty();
			}
		}
		if (expr instanceof RuntimeUnaryExpression u && u.operator() == RuntimeUnaryOperator.NEGATE) {
			return extractNumber(u.operand()).map(BigDecimal::negate);
		}
		return Optional.empty();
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
