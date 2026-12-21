package io.finmsg.dmn.verifier.ortools;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.fixture.DmnTableHealthVerifierProvider;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link java.util.ServiceLoader} provider exposing OR-Tools CP-SAT table
 * health verification and 1-click {@code .decision} witness test generation to
 * {@code dmn-lsp} ({@code dmn/proveTableHealth}).
 */
public final class OrToolsTableHealthVerifierProvider implements DmnTableHealthVerifierProvider {

	@Override
	public String providerId() {
		return "cp-sat";
	}

	@Override
	public Map<String, Object> proveTableHealth(DmnCompiledModel compiled, String decisionName) {
		DmnOrToolsVerifier verifier = new DmnOrToolsVerifier();
		Map<String, DmnTableHealthProof> allProofs = verifier.verifyModel(compiled);
		List<DmnTableHealthProof> selected = new ArrayList<>();
		if (decisionName != null && !decisionName.isBlank()) {
			DmnTableHealthProof p = allProofs.get(decisionName);
			if (p == null) {
				return Map.of("ok", false, "available", true, "provider", providerId(), "error",
						"Decision '" + decisionName + "' is not a decision table. Available: " + allProofs.keySet());
			}
			selected.add(p);
		} else {
			selected.addAll(allProofs.values());
		}

		List<Map<String, Object>> tableMaps = new ArrayList<>(selected.size());
		StringBuilder renderedTests = new StringBuilder();
		boolean allHealthy = true;

		for (DmnTableHealthProof p : selected) {
			if (!p.isHealthy()) {
				allHealthy = false;
			}
			Map<String, Object> tm = new LinkedHashMap<>();
			tm.put("decision", p.decisionName());
			tm.put("hitPolicy", p.hitPolicy().name());
			tm.put("ruleCount", p.ruleCount());
			tm.put("healthy", p.isHealthy());
			tm.put("complete", p.isComplete());
			tm.put("disjoint", p.isDisjoint());
			tm.put("completenessStatus", p.completenessStatus().name());
			tm.put("overlapStatus", p.overlapStatus().name());
			tm.put("solveTimeMs", p.solveTimeMs());
			tm.put("unsupportedReasons", p.unsupportedReasons());

			List<Map<String, Object>> gaps = new ArrayList<>();
			for (int i = 0; i < p.gapWitnesses().size(); i++) {
				Map<String, Object> w = p.gapWitnesses().get(i);
				gaps.add(toJsonFriendlyMap(w));
				appendWitnessTest(renderedTests, p.decisionName(), "gap_witness_" + (i + 1), w, null);
			}
			tm.put("gapWitnesses", gaps);

			List<Map<String, Object>> overlaps = new ArrayList<>();
			for (int i = 0; i < p.overlapWitnesses().size(); i++) {
				OverlapWitness ow = p.overlapWitnesses().get(i);
				Map<String, Object> om = new LinkedHashMap<>();
				om.put("ruleNumbers", ow.ruleNumbers());
				om.put("witnessInputs", toJsonFriendlyMap(ow.witnessInputs()));
				overlaps.add(om);
				Object out = null;
				try {
					out = compiled.evaluateDecision(p.decisionName(), ow.witnessInputs());
				} catch (RuntimeException ignored) {
					// UNIQUE/ANY overlap intentionally throws DmnEvaluationException at runtime
				}
				appendWitnessTest(renderedTests, p.decisionName(), "overlap_rules_" + ow.ruleNumbers(),
						ow.witnessInputs(), out);
			}
			tm.put("overlapWitnesses", overlaps);

			List<Map<String, Object>> dead = new ArrayList<>();
			for (DeadRuleFinding f : p.deadRules()) {
				Map<String, Object> dm = new LinkedHashMap<>();
				dm.put("ruleNumber", f.ruleNumber());
				dm.put("kind", f.kind().name());
				dm.put("shadowedByRules", f.shadowedByRules());
				dead.add(dm);
			}
			tm.put("deadRules", dead);
			tableMaps.add(tm);
		}

		Map<String, Object> res = new LinkedHashMap<>();
		res.put("ok", true);
		res.put("available", true);
		res.put("provider", providerId());
		res.put("allHealthy", allHealthy);
		res.put("tables", tableMaps);
		res.put("renderedWitnessTests", renderedTests.toString().stripTrailing());
		return res;
	}

	private static void appendWitnessTest(StringBuilder sb, String decisionName, String label,
			Map<String, Object> inputs, Object expectedOutput) {
		sb.append("\ntest \"").append(decisionName).append(" ").append(label).append("\" {\n");
		for (var e : inputs.entrySet()) {
			sb.append("  given ").append(e.getKey()).append(" = ").append(formatDslLiteral(e.getValue())).append("\n");
		}
		sb.append("  expect ").append(decisionName).append(" = ").append(formatDslLiteral(expectedOutput))
				.append("\n}\n");
	}

	private static String formatDslLiteral(Object v) {
		if (v == null) {
			return "null";
		}
		if (v instanceof BigDecimal bd) {
			return bd.toPlainString();
		}
		if (v instanceof Boolean b) {
			return b.toString();
		}
		if (v instanceof String s) {
			return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
		}
		return String.valueOf(v);
	}

	private static Map<String, Object> toJsonFriendlyMap(Map<String, Object> raw) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (var e : raw.entrySet()) {
			Object v = e.getValue();
			out.put(e.getKey(), v instanceof BigDecimal bd ? bd.toPlainString() : v);
		}
		return out;
	}
}
