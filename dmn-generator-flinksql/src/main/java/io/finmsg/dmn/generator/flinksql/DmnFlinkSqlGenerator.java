package io.finmsg.dmn.generator.flinksql;

import io.finmsg.dmn.ir.*;
import io.finmsg.dmn.ir.sql.SqlCteOptimizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure-CTE and hybrid Apache Flink SQL generator from DMN Runtime IR.
 *
 * <p>
 * Emits stateless, topologically ordered {@code WITH cte_N AS (...)} SQL
 * queries suitable for both bounded batch and append-only streaming message
 * enrichment, plus optional Flink DDL and lossless hybrid
 * {@link FlinkSqlDecisionFunction} fallback for full OMG DMN TCK compliance.
 */
public final class DmnFlinkSqlGenerator {

	public static final String FALLBACK_PAYLOAD_COLUMN = "__dmn_feel_inputs";
	private static final AtomicLong MODEL_SEQUENCE = new AtomicLong(1);

	public DmnFlinkSqlGeneratorResult generate(RuntimeOptimizedModel optimizedModel) {
		return generate(optimizedModel, DmnFlinkSqlGeneratorOptions.defaults());
	}

	/**
	 * Builds a single focused pure-CTE Flink SQL query evaluating only the
	 * specified {@code targetDecisionIds} and their transitive dependencies.
	 */
	public String generateSubsetQuery(RuntimeOptimizedModel optimizedModel, DmnFlinkSqlGeneratorOptions options,
			Set<Integer> targetDecisionIds) {
		Objects.requireNonNull(optimizedModel, "optimizedModel");
		Objects.requireNonNull(options, "options");
		RuntimeModel model = optimizedModel.model();
		Map<Integer, String> slotNames = new LinkedHashMap<>();
		for (RuntimeInput input : model.inputs()) {
			slotNames.put(input.valueSlot(),
					options.customSlotNames().getOrDefault(input.valueSlot(), "input_" + input.valueSlot()));
		}
		for (RuntimeDecision decision : model.decisions()) {
			slotNames.put(decision.resultSlot(),
					options.customSlotNames().getOrDefault(decision.resultSlot(), "decision_" + decision.resultSlot()));
		}
		Map<Integer, RuntimeBkm> bkmBySlot = new HashMap<>();
		for (RuntimeBkm bkm : model.businessKnowledgeModels()) {
			slotNames.put(bkm.resultSlot(),
					options.customSlotNames().getOrDefault(bkm.resultSlot(), "bkm_" + bkm.resultSlot()));
			bkmBySlot.put(bkm.resultSlot(), bkm);
		}
		for (RuntimeDecision dec : model.decisions()) {
			if (dec.expression().isPresent() && dec.expression().get() instanceof RuntimeFunctionDefinition fn) {
				bkmBySlot.put(dec.resultSlot(), new RuntimeBkm(dec.id(), dec.resultSlot(), dec.type(),
						dec.dependencies(), RuntimeFunctionKind.FEEL, Optional.of(fn)));
			}
		}
		List<RuntimeDecision> ordered = topologicalOrder(model.decisions());
		Map<Integer, RuntimeDecision> byId = new LinkedHashMap<>();
		for (RuntimeDecision d : ordered) {
			byId.put(d.id(), d);
		}
		Set<Integer> needed = new LinkedHashSet<>();
		for (Integer targetId : targetDecisionIds) {
			RuntimeDecision target = byId.get(targetId);
			if (target != null) {
				collectDeps(target, byId, needed);
			}
		}
		List<RuntimeDecision> subset = ordered.stream().filter(d -> needed.contains(d.id())).toList();
		FlinkSqlExpressionEmitter emitter = new FlinkSqlExpressionEmitter(slotNames, bkmBySlot,
				extractContextFunctions(model), options);
		FlinkSqlConstantFolder constFolder = new FlinkSqlConstantFolder(model, options.externalJavaPolicy());
		Map<Integer, String> decisionSql = new LinkedHashMap<>();
		Map<Integer, List<FlinkSqlExpressionEmitter.UnnestStep>> decisionUnnests = new LinkedHashMap<>();
		for (RuntimeDecision decision : subset) {
			var folded = constFolder.tryFoldDecisionToSql(decision, options);
			if (folded.isPresent()) {
				decisionSql.put(decision.id(), folded.get());
			} else {
				decisionSql.put(decision.id(), emitter.emitDecision(decision));
				List<FlinkSqlExpressionEmitter.UnnestStep> unnests = emitter.drainPendingUnnests();
				if (!unnests.isEmpty()) {
					decisionUnnests.put(decision.id(), unnests);
				}
			}
		}
		return subset.isEmpty()
				? "SELECT * FROM " + FlinkSqlTypeMapper.quoteIdentifier(options.inputTableName())
				: buildCteQuery(subset, decisionSql, decisionUnnests, slotNames, options, false);
	}

	/**
	 * Returns the IDs of all decisions in {@code model} that have zero transitive
	 * dependency on any runtime input slot.
	 */
	public static Set<Integer> findInputFreeDecisions(RuntimeModel model) {
		FlinkSqlConstantFolder folder = new FlinkSqlConstantFolder(model,
				io.finmsg.dmn.runtime.ExternalJavaPolicy.denyAll());
		Set<Integer> result = new LinkedHashSet<>();
		for (RuntimeDecision d : model.decisions()) {
			if (folder.isInputFree(d)) {
				result.add(d.id());
			}
		}
		return result;
	}

	/**
	 * Diagnoses why each non-native decision in {@code model} cannot be emitted as
	 * pure native Flink SQL. Returns an empty map when every decision is 100%
	 * native.
	 */
	public Map<Integer, String> diagnoseFallbackReasons(RuntimeOptimizedModel optimizedModel,
			DmnFlinkSqlGeneratorOptions options) {
		RuntimeModel model = optimizedModel.model();
		Map<Integer, String> slotNames = new LinkedHashMap<>();
		for (RuntimeInput input : model.inputs()) {
			slotNames.put(input.valueSlot(),
					options.customSlotNames().getOrDefault(input.valueSlot(), "input_" + input.valueSlot()));
		}
		for (RuntimeDecision decision : model.decisions()) {
			slotNames.put(decision.resultSlot(),
					options.customSlotNames().getOrDefault(decision.resultSlot(), "decision_" + decision.resultSlot()));
		}
		Map<Integer, RuntimeBkm> bkmBySlot = new HashMap<>();
		for (RuntimeBkm bkm : model.businessKnowledgeModels()) {
			slotNames.put(bkm.resultSlot(),
					options.customSlotNames().getOrDefault(bkm.resultSlot(), "bkm_" + bkm.resultSlot()));
			bkmBySlot.put(bkm.resultSlot(), bkm);
		}
		FlinkSqlExpressionEmitter emitter = new FlinkSqlExpressionEmitter(slotNames, bkmBySlot,
				extractContextFunctions(model), options);
		FlinkSqlConstantFolder constFolder = new FlinkSqlConstantFolder(model, options.externalJavaPolicy());
		Map<Integer, String> reasons = new LinkedHashMap<>();
		for (RuntimeDecision decision : topologicalOrder(model.decisions())) {
			if (constFolder.tryFoldDecisionToSql(decision, options).isPresent()) {
				continue;
			}
			try {
				emitter.emitDecision(decision);
			} catch (UnsupportedFlinkSqlException ex) {
				reasons.put(decision.id(), ex.getMessage());
			}
		}
		return reasons;
	}

	public DmnFlinkSqlGeneratorResult generate(RuntimeOptimizedModel optimizedModel,
			DmnFlinkSqlGeneratorOptions options) {
		Objects.requireNonNull(optimizedModel, "optimizedModel");
		Objects.requireNonNull(options, "options");

		RuntimeModel model = optimizedModel.model();
		Map<Integer, String> slotNames = new LinkedHashMap<>();
		Map<String, String> inputColumns = new LinkedHashMap<>();
		for (RuntimeInput input : model.inputs()) {
			String name = options.customSlotNames().getOrDefault(input.valueSlot(), "input_" + input.valueSlot());
			slotNames.put(input.valueSlot(), name);
			inputColumns.put(name, FlinkSqlTypeMapper.toFlinkSqlType(input.type(), options));
		}

		Map<String, String> outputColumns = new LinkedHashMap<>();
		for (RuntimeDecision decision : model.decisions()) {
			String name = options.customSlotNames().getOrDefault(decision.resultSlot(),
					"decision_" + decision.resultSlot());
			slotNames.put(decision.resultSlot(), name);
			outputColumns.put(name, FlinkSqlTypeMapper.toFlinkSqlType(decision.type(), options));
		}

		Map<Integer, RuntimeBkm> bkmBySlot = new HashMap<>();
		for (RuntimeBkm bkm : model.businessKnowledgeModels()) {
			String name = options.customSlotNames().getOrDefault(bkm.resultSlot(), "bkm_" + bkm.resultSlot());
			slotNames.put(bkm.resultSlot(), name);
			bkmBySlot.put(bkm.resultSlot(), bkm);
		}
		for (RuntimeDecision dec : model.decisions()) {
			if (dec.expression().isPresent() && dec.expression().get() instanceof RuntimeFunctionDefinition fn) {
				bkmBySlot.put(dec.resultSlot(), new RuntimeBkm(dec.id(), dec.resultSlot(), dec.type(),
						dec.dependencies(), RuntimeFunctionKind.FEEL, Optional.of(fn)));
			}
		}

		FlinkSqlExpressionEmitter emitter = new FlinkSqlExpressionEmitter(slotNames, bkmBySlot,
				extractContextFunctions(model), options);
		FlinkSqlConstantFolder constFolder = new FlinkSqlConstantFolder(model, options.externalJavaPolicy());
		List<RuntimeDecision> ordered = topologicalOrder(model.decisions());

		Map<Integer, String> decisionSql = new LinkedHashMap<>();
		Map<Integer, List<FlinkSqlExpressionEmitter.UnnestStep>> decisionUnnests = new LinkedHashMap<>();
		Map<Integer, DmnFlinkSqlGeneratorResult.DecisionRoute> routes = new LinkedHashMap<>();
		Map<String, FlinkSqlDecisionFunction> functions = new LinkedHashMap<>();
		long modelSeq = MODEL_SEQUENCE.getAndIncrement();

		for (RuntimeDecision decision : ordered) {
			// 1. Pure compile-time constant decision (zero input dependency -> pure native
			// SQL literal)
			var folded = constFolder.tryFoldDecisionToSql(decision, options);
			if (folded.isPresent()) {
				decisionSql.put(decision.id(), folded.get());
				routes.put(decision.id(), DmnFlinkSqlGeneratorResult.DecisionRoute.NATIVE);
				continue;
			}
			// 2. Pure stateless Flink SQL expression / decision-table lowering
			boolean dependsOnFallback = decision.dependencies().stream()
					.anyMatch(dep -> routes.get(dep) == DmnFlinkSqlGeneratorResult.DecisionRoute.FALLBACK);
			if (!dependsOnFallback) {
				try {
					String sqlExpr = emitter.emitDecision(decision);
					decisionSql.put(decision.id(), sqlExpr);
					List<FlinkSqlExpressionEmitter.UnnestStep> unnests = emitter.drainPendingUnnests();
					if (!unnests.isEmpty()) {
						decisionUnnests.put(decision.id(), unnests);
					}
					routes.put(decision.id(), DmnFlinkSqlGeneratorResult.DecisionRoute.NATIVE);
					continue;
				} catch (UnsupportedFlinkSqlException ex) {
					emitter.drainPendingUnnests();
					if (!options.hybridUdfFallback()) {
						throw ex;
					}
				}
			}
			// 3. Opt-in lossless hybrid ScalarFunction fallback
			String fnName = "dmn_flink_" + modelSeq + "_" + decision.id();
			functions.put(fnName,
					new FlinkSqlDecisionFunction(fnName, model, decision.id(), options.externalJavaPolicy()));
			decisionSql.put(decision.id(),
					fnName + "(" + FlinkSqlTypeMapper.quoteIdentifier(FALLBACK_PAYLOAD_COLUMN) + ")");
			routes.put(decision.id(), DmnFlinkSqlGeneratorResult.DecisionRoute.FALLBACK);
		}

		Map<String, String> sqlFiles = new LinkedHashMap<>();
		for (RuntimeDecision decision : ordered) {
			List<RuntimeDecision> closure = dependencyClosure(decision, ordered);
			sqlFiles.put("Decision_" + decision.resultSlot() + ".sql",
					buildCteQuery(closure, decisionSql, decisionUnnests, slotNames, options, !functions.isEmpty()));
		}

		String allDecisionsSql = ordered.isEmpty()
				? "SELECT * FROM " + FlinkSqlTypeMapper.quoteIdentifier(options.inputTableName())
				: buildCteQuery(ordered, decisionSql, decisionUnnests, slotNames, options, !functions.isEmpty());
		sqlFiles.put("AllDecisions.sql", allDecisionsSql);

		List<RuntimeDecision> nativeOnly = ordered.stream()
				.filter(d -> routes.get(d.id()) == DmnFlinkSqlGeneratorResult.DecisionRoute.NATIVE).toList();
		String nativeDecisionsSql = nativeOnly.isEmpty()
				? "SELECT * FROM " + FlinkSqlTypeMapper.quoteIdentifier(options.inputTableName())
				: buildCteQuery(nativeOnly, decisionSql, decisionUnnests, slotNames, options, false);
		sqlFiles.put("NativeDecisions.sql", nativeDecisionsSql);

		sqlFiles.put("SchemaDdl.sql", buildSchemaDdl(inputColumns, options, !functions.isEmpty()));
		if (options.sinkTableName().isPresent()) {
			sqlFiles.put("EnrichmentJob.sql", "INSERT INTO "
					+ FlinkSqlTypeMapper.quoteIdentifier(options.sinkTableName().get()) + "\n" + allDecisionsSql);
		}

		return new DmnFlinkSqlGeneratorResult(sqlFiles, inputColumns, outputColumns, functions, routes);
	}

	private static String buildCteQuery(List<RuntimeDecision> decisions, Map<Integer, String> decisionSql,
			Map<Integer, List<FlinkSqlExpressionEmitter.UnnestStep>> decisionUnnests, Map<Integer, String> slotNames,
			DmnFlinkSqlGeneratorOptions options, boolean hasFallback) {
		boolean anyUnnest = decisions.stream()
				.anyMatch(d -> !decisionUnnests.getOrDefault(d.id(), List.of()).isEmpty());
		StringBuilder sb = new StringBuilder();
		sb.append("WITH\n");
		sb.append("  cte_0 AS (\n");
		if (anyUnnest) {
			String rowKeyExpr = !options.passthroughColumns().isEmpty()
					? "CAST(" + FlinkSqlTypeMapper.quoteIdentifier(options.passthroughColumns().get(0)) + " AS STRING)"
					: "'1'";
			sb.append("    SELECT *, ").append(rowKeyExpr).append(" AS `__dmn_row_id` FROM ")
					.append(FlinkSqlTypeMapper.quoteIdentifier(options.inputTableName())).append("\n");
		} else {
			sb.append("    SELECT * FROM ").append(FlinkSqlTypeMapper.quoteIdentifier(options.inputTableName()))
					.append("\n");
		}
		sb.append("  )");

		// Group decisions into topological layers so independent decisions share a
		// single CTE
		// (prevents deep 1,000+ nested CTE chains in Calcite/Flink planner).
		Set<Integer> emittedIds = new LinkedHashSet<>();
		List<RuntimeDecision> remaining = new ArrayList<>(decisions);
		String prevCte = "cte_0";
		int step = 1;
		while (!remaining.isEmpty()) {
			List<RuntimeDecision> layer = new ArrayList<>();
			for (RuntimeDecision d : remaining) {
				boolean ready = true;
				for (Integer depId : d.dependencies()) {
					if (!emittedIds.contains(depId) && remaining.stream().anyMatch(r -> r.id() == depId)) {
						ready = false;
						break;
					}
				}
				if (ready) {
					String dSql = decisionSql.get(d.id());
					if (dSql != null) {
						for (RuntimeDecision other : remaining) {
							if (other.id() != d.id() && !emittedIds.contains(other.id())) {
								String otherCol = FlinkSqlTypeMapper.quoteIdentifier(slotNames.get(other.resultSlot()));
								if (dSql.contains(otherCol)) {
									ready = false;
									break;
								}
							}
						}
					}
				}
				if (ready) {
					layer.add(d);
				}
			}
			if (layer.isEmpty()) {
				layer.add(remaining.get(0));
			}
			// Materialize any CTE-level LEFT JOIN UNNEST steps required by this layer.
			// Group independent unnest steps into a single CTE to avoid exponential CTE
			// re-expansion in Calcite when multiple unnests appear in the same layer.
			List<FlinkSqlExpressionEmitter.UnnestStep> layerUnnests = new ArrayList<>();
			for (RuntimeDecision d : layer) {
				layerUnnests.addAll(decisionUnnests.getOrDefault(d.id(), List.of()));
			}
			int uIdx = 0;
			while (uIdx < layerUnnests.size()) {
				List<FlinkSqlExpressionEmitter.UnnestStep> wave = new ArrayList<>();
				Set<String> waveCols = new LinkedHashSet<>();
				while (uIdx < layerUnnests.size()) {
					FlinkSqlExpressionEmitter.UnnestStep u = layerUnnests.get(uIdx);
					boolean dependsOnWave = false;
					for (String wc : waveCols) {
						if (u.fromClause().contains(wc) || u.aggExpr().contains(wc)
								|| (u.whereClause() != null && u.whereClause().contains(wc))
								|| (u.customSubquery() != null && u.customSubquery().contains(wc))) {
							dependsOnWave = true;
							break;
						}
					}
					if (dependsOnWave && !wave.isEmpty()) {
						break;
					}
					wave.add(u);
					waveCols.add(u.resultCol());
					uIdx++;
				}
				String unnestCte = "cte_" + step++;
				sb.append(",\n  ").append(unnestCte).append(" AS (\n");
				sb.append("    SELECT\n");
				sb.append("      ").append(prevCte).append(".*");
				for (int wi = 0; wi < wave.size(); wi++) {
					String colQuoted = FlinkSqlTypeMapper.quoteIdentifier(wave.get(wi).resultCol());
					sb.append(",\n      _agg_").append(wi).append(".").append(colQuoted);
				}
				sb.append("\n    FROM ").append(prevCte).append("\n");
				for (int wi = 0; wi < wave.size(); wi++) {
					FlinkSqlExpressionEmitter.UnnestStep u = wave.get(wi);
					String colQuoted = FlinkSqlTypeMapper.quoteIdentifier(u.resultCol());
					sb.append("    LEFT JOIN (\n");
					if (u.customSubquery() != null) {
						sb.append("      ").append(u.customSubquery().replace("{prevCte}", prevCte)).append("\n");
					} else {
						sb.append("      SELECT\n");
						sb.append("        `__dmn_row_id`,\n");
						sb.append("        ").append(u.aggExpr()).append(" AS ").append(colQuoted).append("\n");
						sb.append("      FROM ").append(prevCte).append("\n");
						if (u.fromClause().endsWith(" ON TRUE")) {
							sb.append("      LEFT JOIN ").append(u.fromClause()).append("\n");
						} else {
							sb.append("      LEFT JOIN ").append(u.fromClause()).append(" ON TRUE\n");
						}
						if (u.whereClause() != null && !u.whereClause().isBlank()) {
							sb.append("      WHERE ").append(u.whereClause()).append("\n");
						}
						sb.append("      GROUP BY `__dmn_row_id`\n");
					}
					sb.append("    ) AS _agg_").append(wi).append(" ON ").append(prevCte)
							.append(".`__dmn_row_id` = _agg_").append(wi).append(".`__dmn_row_id`\n");
				}
				sb.append("  )");
				prevCte = unnestCte;
			}
			// SQL-OPT-01: Partition large topological layers into bounded Janino
			// Whole-Stage CodeGen stages (~12 KB SQL budget) and hoist repeated
			// subexpressions into compact pre-stage CSE CTEs.
			List<List<RuntimeDecision>> boundedStages = SqlCteOptimizer.partitionByCodegenBudget(layer,
					d -> decisionSql.getOrDefault(d.id(), "").length(),
					SqlCteOptimizer.DEFAULT_JANINO_STAGE_CHAR_BUDGET);
			for (int sIdx = 0; sIdx < boundedStages.size(); sIdx++) {
				List<RuntimeDecision> stageDecisions = boundedStages.get(sIdx);
				Map<String, String> stageExprs = new LinkedHashMap<>();
				for (RuntimeDecision d : stageDecisions) {
					stageExprs.put(slotNames.get(d.resultSlot()), decisionSql.get(d.id()));
				}
				SqlCteOptimizer.CseResult cse = SqlCteOptimizer.extractCommonSubexpressions(stageExprs, step);
				if (cse.hasHoisted()) {
					String cseCte = "cte_" + step++;
					sb.append(",\n  ").append(cseCte).append(" AS (\n");
					sb.append("    SELECT\n");
					sb.append("      ").append(prevCte).append(".*");
					for (var hoisted : cse.hoistedColumns().entrySet()) {
						sb.append(",\n      ").append(hoisted.getValue()).append(" AS ")
								.append(FlinkSqlTypeMapper.quoteIdentifier(hoisted.getKey()));
					}
					sb.append("\n    FROM ").append(prevCte).append("\n  )");
					prevCte = cseCte;
				}
				String nextCte = "cte_" + step++;
				sb.append(",\n  ").append(nextCte).append(" AS (\n");
				sb.append("    SELECT\n");
				sb.append("      ").append(prevCte).append(".*");
				for (RuntimeDecision d : stageDecisions) {
					String rawName = slotNames.get(d.resultSlot());
					String alias = FlinkSqlTypeMapper.quoteIdentifier(rawName);
					sb.append(",\n      ").append(cse.rewrittenExpressions().get(rawName)).append(" AS ").append(alias);
					emittedIds.add(d.id());
				}
				sb.append("\n    FROM ").append(prevCte);
				boolean hasMoreStages = (sIdx + 1 < boundedStages.size()) || (remaining.size() > layer.size());
				if (hasMoreStages && step >= 3) {
					sb.append(" CROSS JOIN UNNEST(ARRAY[1]) AS `_f_").append(step).append("`(`_v_").append(step)
							.append("`)");
				}
				sb.append("\n  )");
				prevCte = nextCte;
			}
			remaining.removeAll(layer);
		}

		sb.append("\nSELECT ");
		if (!options.passthroughColumns().isEmpty()) {
			StringJoiner cols = new StringJoiner(", ");
			for (String col : options.passthroughColumns()) {
				cols.add(FlinkSqlTypeMapper.quoteIdentifier(col));
			}
			for (RuntimeDecision decision : decisions) {
				cols.add(FlinkSqlTypeMapper.quoteIdentifier(slotNames.get(decision.resultSlot())));
			}
			sb.append(cols);
		} else {
			sb.append("*");
		}
		sb.append(" FROM ").append(prevCte);
		return sb.toString();
	}

	private static String buildSchemaDdl(Map<String, String> inputColumns, DmnFlinkSqlGeneratorOptions options,
			boolean hasFallback) {
		StringBuilder sb = new StringBuilder();
		sb.append("CREATE TABLE ").append(FlinkSqlTypeMapper.quoteIdentifier(options.inputTableName())).append(" (\n");
		StringJoiner cols = new StringJoiner(",\n");
		for (String pass : options.passthroughColumns()) {
			cols.add("  " + FlinkSqlTypeMapper.quoteIdentifier(pass) + " STRING");
		}
		for (Map.Entry<String, String> entry : inputColumns.entrySet()) {
			cols.add("  " + FlinkSqlTypeMapper.quoteIdentifier(entry.getKey()) + " " + entry.getValue());
		}
		if (hasFallback) {
			cols.add("  " + FlinkSqlTypeMapper.quoteIdentifier(FALLBACK_PAYLOAD_COLUMN) + " STRING");
		}
		sb.append(cols).append("\n)");
		return sb.toString();
	}

	private static Map<Integer, Map<String, RuntimeFunctionDefinition>> extractContextFunctions(RuntimeModel model) {
		Map<Integer, Map<String, RuntimeFunctionDefinition>> result = new HashMap<>();
		for (RuntimeDecision dec : model.decisions()) {
			if (dec.expression().isPresent() && dec.expression().get() instanceof RuntimeContextExpression ctx) {
				Map<String, RuntimeFunctionDefinition> fns = new HashMap<>();
				for (RuntimeContextEntry entry : ctx.entries()) {
					if (!entry.name().isEmpty() && entry.expression() instanceof RuntimeFunctionDefinition fn) {
						fns.put(entry.name(), fn);
					}
				}
				if (!fns.isEmpty()) {
					result.put(dec.resultSlot(), fns);
				}
			}
		}
		return result;
	}

	private static List<RuntimeDecision> topologicalOrder(List<RuntimeDecision> decisions) {
		Map<Integer, RuntimeDecision> byId = new LinkedHashMap<>();
		for (RuntimeDecision d : decisions) {
			byId.put(d.id(), d);
		}
		List<RuntimeDecision> ordered = new ArrayList<>();
		Set<Integer> visited = new LinkedHashSet<>();
		for (RuntimeDecision d : decisions) {
			visit(d, byId, visited, ordered);
		}
		return ordered;
	}

	private static void visit(RuntimeDecision decision, Map<Integer, RuntimeDecision> byId, Set<Integer> visited,
			List<RuntimeDecision> ordered) {
		if (!visited.add(decision.id())) {
			return;
		}
		for (Integer depId : decision.dependencies()) {
			RuntimeDecision dep = byId.get(depId);
			if (dep != null) {
				visit(dep, byId, visited, ordered);
			}
		}
		ordered.add(decision);
	}

	private static List<RuntimeDecision> dependencyClosure(RuntimeDecision target, List<RuntimeDecision> ordered) {
		Map<Integer, RuntimeDecision> byId = new LinkedHashMap<>();
		for (RuntimeDecision d : ordered) {
			byId.put(d.id(), d);
		}
		Set<Integer> needed = new LinkedHashSet<>();
		collectDeps(target, byId, needed);
		return ordered.stream().filter(d -> needed.contains(d.id())).toList();
	}

	private static void collectDeps(RuntimeDecision decision, Map<Integer, RuntimeDecision> byId, Set<Integer> needed) {
		if (!needed.add(decision.id())) {
			return;
		}
		for (Integer depId : decision.dependencies()) {
			RuntimeDecision dep = byId.get(depId);
			if (dep != null) {
				collectDeps(dep, byId, needed);
			}
		}
	}
}
