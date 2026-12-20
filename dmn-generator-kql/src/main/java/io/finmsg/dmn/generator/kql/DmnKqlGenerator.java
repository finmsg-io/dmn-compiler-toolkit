package io.finmsg.dmn.generator.kql;

import io.finmsg.dmn.ir.*;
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

/**
 * Pure Microsoft KQL generator for Azure Data Explorer (ADX), Microsoft Fabric
 * Real-Time Intelligence, and Microsoft Sentinel (ADR-0029).
 *
 * <p>
 * Lowers an optimized DMN Runtime IR model into deterministic, zero-UDF KQL
 * tabular enrichment queries and deployable {@code .create-or-alter function}
 * DDL preserving exact 128-bit {@code decimal} arithmetic and FEEL three-valued
 * null semantics.
 */
public final class DmnKqlGenerator {

	public DmnKqlGeneratorResult generate(RuntimeOptimizedModel optimizedModel) {
		return generate(optimizedModel, DmnKqlGeneratorOptions.defaults());
	}

	public DmnKqlGeneratorResult generate(RuntimeOptimizedModel optimizedModel, DmnKqlGeneratorOptions options) {
		Objects.requireNonNull(optimizedModel, "optimizedModel");
		Objects.requireNonNull(options, "options");

		RuntimeModel model = optimizedModel.model();
		Map<Integer, String> slotNames = new LinkedHashMap<>();
		Map<String, String> inputColumns = new LinkedHashMap<>();
		for (RuntimeInput input : model.inputs()) {
			String name = options.customSlotNames().getOrDefault(input.valueSlot(), "input_" + input.valueSlot());
			slotNames.put(input.valueSlot(), name);
			inputColumns.put(name, KqlTypeMapper.toKqlType(input.type()));
		}

		Map<Integer, RuntimeBkm> bkmBySlot = new HashMap<>();
		for (RuntimeBkm bkm : model.businessKnowledgeModels()) {
			String name = options.customSlotNames().getOrDefault(bkm.resultSlot(), "bkm_" + bkm.resultSlot());
			slotNames.put(bkm.resultSlot(), name);
			bkmBySlot.put(bkm.resultSlot(), bkm);
		}

		for (RuntimeDecision decision : model.decisions()) {
			String name = options.customSlotNames().getOrDefault(decision.resultSlot(),
					"decision_" + decision.resultSlot());
			slotNames.put(decision.resultSlot(), name);
			if (decision.expression().isPresent()
					&& decision.expression().get() instanceof RuntimeFunctionDefinition fn) {
				bkmBySlot.put(decision.resultSlot(), new RuntimeBkm(decision.id(), decision.resultSlot(),
						decision.type(), decision.dependencies(), RuntimeFunctionKind.FEEL, Optional.of(fn)));
			}
		}

		List<RuntimeDecision> ordered = selectAndOrderDecisions(model.decisions(), options.targetDecisionIds());
		Map<Integer, Map<String, RuntimeFunctionDefinition>> contextFunctions = extractContextFunctions(model);
		KqlExpressionEmitter emitter = new KqlExpressionEmitter(slotNames, bkmBySlot, contextFunctions,
				options.externalJavaPolicy());
		KqlConstantFolder constFolder = new KqlConstantFolder(model, options.externalJavaPolicy());

		Map<String, String> outputColumns = new LinkedHashMap<>();
		List<DecisionStep> steps = new ArrayList<>();
		for (RuntimeDecision decision : ordered) {
			if (decision.expression().isPresent() && decision.expression().get() instanceof RuntimeFunctionDefinition) {
				continue;
			}
			String colName = slotNames.get(decision.resultSlot());
			String kqlExpr = constFolder.tryFoldDecisionToKql(decision).orElseGet(() -> emitter.emitDecision(decision));
			steps.add(new DecisionStep(colName, kqlExpr));
			outputColumns.put(colName, KqlTypeMapper.toKqlType(decision.type()));
		}

		String tabularKql = buildTabularQuery(options.inputTableName(), steps, options, outputColumns);
		String storedFunctionKql = buildStoredFunctionDdl(steps, options, inputColumns, outputColumns);

		Map<String, String> files = new LinkedHashMap<>();
		files.put(DmnKqlGeneratorResult.TABULAR_QUERY_FILE, tabularKql);
		files.put(DmnKqlGeneratorResult.STORED_FUNCTION_FILE, storedFunctionKql);

		return new DmnKqlGeneratorResult(files, inputColumns, outputColumns, options.outputMode());
	}

	/**
	 * Diagnoses any decisions in {@code optimizedModel} that cannot currently be
	 * lowered natively to pure KQL. Returns an empty map when every decision is
	 * 100% native KQL.
	 */
	public Map<Integer, String> diagnoseUnsupportedReasons(RuntimeOptimizedModel optimizedModel,
			DmnKqlGeneratorOptions options) {
		Objects.requireNonNull(optimizedModel, "optimizedModel");
		Objects.requireNonNull(options, "options");
		RuntimeModel model = optimizedModel.model();
		Map<Integer, String> slotNames = new LinkedHashMap<>();
		for (RuntimeInput input : model.inputs()) {
			slotNames.put(input.valueSlot(),
					options.customSlotNames().getOrDefault(input.valueSlot(), "input_" + input.valueSlot()));
		}
		Map<Integer, RuntimeBkm> bkmBySlot = new HashMap<>();
		for (RuntimeBkm bkm : model.businessKnowledgeModels()) {
			slotNames.put(bkm.resultSlot(),
					options.customSlotNames().getOrDefault(bkm.resultSlot(), "bkm_" + bkm.resultSlot()));
			bkmBySlot.put(bkm.resultSlot(), bkm);
		}
		for (RuntimeDecision decision : model.decisions()) {
			slotNames.put(decision.resultSlot(),
					options.customSlotNames().getOrDefault(decision.resultSlot(), "decision_" + decision.resultSlot()));
			if (decision.expression().isPresent()
					&& decision.expression().get() instanceof RuntimeFunctionDefinition fn) {
				bkmBySlot.put(decision.resultSlot(), new RuntimeBkm(decision.id(), decision.resultSlot(),
						decision.type(), decision.dependencies(), RuntimeFunctionKind.FEEL, Optional.of(fn)));
			}
		}
		Map<Integer, Map<String, RuntimeFunctionDefinition>> contextFunctions = extractContextFunctions(model);
		KqlExpressionEmitter emitter = new KqlExpressionEmitter(slotNames, bkmBySlot, contextFunctions,
				options.externalJavaPolicy());
		KqlConstantFolder constFolder = new KqlConstantFolder(model, options.externalJavaPolicy());
		Map<Integer, String> reasons = new LinkedHashMap<>();
		for (RuntimeDecision decision : selectAndOrderDecisions(model.decisions(), options.targetDecisionIds())) {
			if (decision.expression().isPresent() && decision.expression().get() instanceof RuntimeFunctionDefinition) {
				continue;
			}
			if (constFolder.tryFoldDecisionToKql(decision).isPresent()) {
				continue;
			}
			try {
				emitter.emitDecision(decision);
			} catch (RuntimeException ex) {
				reasons.put(decision.id(), ex.getMessage());
			}
		}
		return reasons;
	}

	private static Map<Integer, Map<String, RuntimeFunctionDefinition>> extractContextFunctions(RuntimeModel model) {
		Map<Integer, Map<String, RuntimeFunctionDefinition>> result = new HashMap<>();
		for (RuntimeDecision decision : model.decisions()) {
			if (decision.expression().isPresent()
					&& decision.expression().get() instanceof RuntimeContextExpression ctx) {
				Map<String, RuntimeFunctionDefinition> fns = new LinkedHashMap<>();
				collectContextFunctions("", ctx, fns);
				if (!fns.isEmpty()) {
					result.put(decision.resultSlot(), fns);
				}
			}
		}
		return result;
	}

	private static void collectContextFunctions(String prefix, RuntimeContextExpression ctx,
			Map<String, RuntimeFunctionDefinition> out) {
		for (RuntimeContextEntry entry : ctx.entries()) {
			if (entry.name().isEmpty()) {
				continue;
			}
			String key = prefix.isEmpty() ? entry.name() : prefix + "." + entry.name();
			if (entry.expression() instanceof RuntimeFunctionDefinition fn) {
				out.put(key, fn);
			} else if (entry.expression() instanceof RuntimeContextExpression nested) {
				collectContextFunctions(key, nested, out);
			}
		}
	}

	private record DecisionStep(String columnName, String expression) {
	}

	private static String buildTabularQuery(String sourceTable, List<DecisionStep> steps,
			DmnKqlGeneratorOptions options, Map<String, String> outputColumns) {
		StringBuilder sb = new StringBuilder();
		appendHeaderComments(sb, options);
		sb.append(KqlTypeMapper.quoteIdentifier(sourceTable)).append('\n');
		for (DecisionStep step : steps) {
			sb.append("| extend ").append(KqlTypeMapper.quoteIdentifier(step.columnName())).append(" = ")
					.append(step.expression()).append('\n');
		}
		if (!options.passthroughColumns().isEmpty()) {
			StringJoiner proj = new StringJoiner(", ");
			for (String col : options.passthroughColumns()) {
				proj.add(KqlTypeMapper.quoteIdentifier(col));
			}
			for (String outCol : outputColumns.keySet()) {
				if (!options.passthroughColumns().contains(outCol)) {
					proj.add(KqlTypeMapper.quoteIdentifier(outCol));
				}
			}
			sb.append("| project ").append(proj).append('\n');
		}
		return sb.toString();
	}

	private static String buildStoredFunctionDdl(List<DecisionStep> steps, DmnKqlGeneratorOptions options,
			Map<String, String> inputColumns, Map<String, String> outputColumns) {
		String fnName = options.functionName()
				.orElseGet(() -> KqlTypeMapper.sanitizeFunctionName(options.modelName().orElse("EvaluateDmnModel")));
		String docstring = options.docstring().orElseGet(() -> buildDefaultDocstring(options));

		StringBuilder sb = new StringBuilder();
		appendHeaderComments(sb, options);
		sb.append(".create-or-alter function with (folder=").append(KqlTypeMapper.stringLiteral(options.folder()))
				.append(", docstring=").append(KqlTypeMapper.stringLiteral(docstring)).append(") ").append(fnName)
				.append("(T:(");
		StringJoiner schema = new StringJoiner(", ");
		for (var col : inputColumns.entrySet()) {
			schema.add(KqlTypeMapper.quoteIdentifier(col.getKey()) + ":" + col.getValue());
		}
		for (String pass : options.passthroughColumns()) {
			if (!inputColumns.containsKey(pass)) {
				schema.add(KqlTypeMapper.quoteIdentifier(pass) + ":dynamic");
			}
		}
		if (schema.length() == 0) {
			schema.add("_rowId:long");
		}
		sb.append(schema).append(")) {\n");
		sb.append("    T\n");
		for (DecisionStep step : steps) {
			sb.append("    | extend ").append(KqlTypeMapper.quoteIdentifier(step.columnName())).append(" = ")
					.append(step.expression()).append('\n');
		}
		if (!options.passthroughColumns().isEmpty()) {
			StringJoiner proj = new StringJoiner(", ");
			for (String col : options.passthroughColumns()) {
				proj.add(KqlTypeMapper.quoteIdentifier(col));
			}
			for (String outCol : outputColumns.keySet()) {
				if (!options.passthroughColumns().contains(outCol)) {
					proj.add(KqlTypeMapper.quoteIdentifier(outCol));
				}
			}
			sb.append("    | project ").append(proj).append('\n');
		}
		sb.append("}\n");
		return sb.toString();
	}

	private static void appendHeaderComments(StringBuilder sb, DmnKqlGeneratorOptions options) {
		sb.append("// Generated by FinMsg DMN Compiler Toolkit (dmn-generator-kql)\n");
		options.modelName().ifPresent(n -> sb.append("// Model: ").append(n).append('\n'));
		options.modelNamespace().ifPresent(ns -> sb.append("// Namespace: ").append(ns).append('\n'));
		options.dmnirSha256().ifPresent(sha -> sb.append("// DMNIR v1.0 SHA-256: ").append(sha).append('\n'));
	}

	private static String buildDefaultDocstring(DmnKqlGeneratorOptions options) {
		StringBuilder ds = new StringBuilder("DMN decision model");
		options.modelName().ifPresent(n -> ds.append(' ').append(n));
		options.dmnirSha256()
				.ifPresent(sha -> ds.append(" (DMNIR sha256=").append(sha, 0, Math.min(12, sha.length())).append(')'));
		return ds.toString();
	}

	private static List<RuntimeDecision> selectAndOrderDecisions(List<RuntimeDecision> decisions,
			Set<Integer> targetDecisionIds) {
		Map<Integer, RuntimeDecision> byId = new LinkedHashMap<>();
		for (RuntimeDecision d : decisions) {
			byId.put(d.id(), d);
		}
		List<RuntimeDecision> ordered = new ArrayList<>();
		Set<Integer> visited = new LinkedHashSet<>();
		if (targetDecisionIds.isEmpty()) {
			for (RuntimeDecision d : decisions) {
				visitDecision(d, byId, visited, ordered);
			}
		} else {
			for (Integer targetId : targetDecisionIds) {
				RuntimeDecision target = byId.get(targetId);
				if (target != null) {
					visitDecision(target, byId, visited, ordered);
				}
			}
		}
		return ordered;
	}

	private static void visitDecision(RuntimeDecision decision, Map<Integer, RuntimeDecision> byId,
			Set<Integer> visited, List<RuntimeDecision> ordered) {
		if (!visited.add(decision.id())) {
			return;
		}
		for (Integer depId : decision.dependencies()) {
			RuntimeDecision dep = byId.get(depId);
			if (dep != null) {
				visitDecision(dep, byId, visited, ordered);
			}
		}
		ordered.add(decision);
	}
}
