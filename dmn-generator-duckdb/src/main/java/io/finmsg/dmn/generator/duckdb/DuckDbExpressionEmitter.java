package io.finmsg.dmn.generator.duckdb;

import io.finmsg.dmn.ir.*;
import io.finmsg.dmn.ir.sql.SqlRangeTreeOptimizer;
import java.util.*;

/**
 * Lowers DMN Runtime IR expressions and decision tables into native zero-UDF
 * DuckDB SQL expressions preserving FEEL three-valued null logic and bounded
 * {@code DECIMAL(p, s)} arithmetic ({@code IDEA-023}).
 */
final class DuckDbExpressionEmitter {

	private final Map<Integer, String> slotNames;
	private final Map<Integer, RuntimeBkm> bkmBySlot;
	private final String decimalType;
	private final Deque<List<String>> lexicalFrames = new ArrayDeque<>();
	private final Set<Integer> activeBkmSlots = new HashSet<>();

	DuckDbExpressionEmitter(Map<Integer, String> slotNames, Map<Integer, RuntimeBkm> bkmBySlot, String decimalType) {
		this.slotNames = slotNames;
		this.bkmBySlot = bkmBySlot;
		this.decimalType = decimalType;
	}

	String emitDecision(RuntimeDecision decision) {
		if (decision.decisionTable().isPresent()) {
			return emitDecisionTable(decision.decisionTable().get(), decision.type());
		}
		if (decision.expression().isPresent()) {
			return emitExpression(decision.expression().get());
		}
		return nullLiteral(decision.type());
	}

	String emitExpression(RuntimeExpression expr) {
		if (expr instanceof RuntimeConstant c) {
			return formatConstant(c);
		}
		if (expr instanceof RuntimeValueReference ref) {
			String col = slotNames.getOrDefault(ref.sourceSlot(), "slot_" + ref.sourceSlot());
			return DuckDbTypeMapper.quoteIdentifier(col);
		}
		if (expr instanceof RuntimeLocalReference local) {
			return resolveLocal(local.lexicalDepth(), local.localSlot());
		}
		if (expr instanceof RuntimeUnaryExpression u) {
			return emitUnary(u);
		}
		if (expr instanceof RuntimeBinaryExpression b) {
			return emitBinary(b);
		}
		if (expr instanceof RuntimeConditionalExpression iff) {
			return "CASE WHEN (" + emitExpression(iff.condition()) + ") IS TRUE THEN "
					+ emitExpression(iff.thenExpression()) + " ELSE " + emitExpression(iff.elseExpression()) + " END";
		}
		if (expr instanceof RuntimeBetweenExpression between) {
			String val = emitExpression(between.value());
			String lo = emitExpression(between.lower());
			String hi = emitExpression(between.upper());
			return "((" + val + ") >= (" + lo + ") AND (" + val + ") <= (" + hi + "))";
		}
		if (expr instanceof RuntimeInExpression inExpr) {
			return emitUnaryTests(emitExpression(inExpr.value()), inExpr.tests());
		}
		if (expr instanceof RuntimeListExpression list) {
			StringJoiner sj = new StringJoiner(", ", "LIST_VALUE(", ")");
			for (RuntimeExpression el : list.elements()) {
				sj.add(emitExpression(el));
			}
			return sj.toString();
		}
		if (expr instanceof RuntimeFunctionCall call) {
			return emitBuiltinCall(call);
		}
		if (expr instanceof RuntimeInvocationExpression inv) {
			return emitInvocation(inv);
		}
		if (expr instanceof RuntimeContextExpression ctx) {
			StringJoiner sj = new StringJoiner(", ", "json_object(", ")");
			for (RuntimeContextEntry entry : ctx.entries()) {
				sj.add(stringLiteral(entry.name())).add(emitExpression(entry.expression()));
			}
			return sj.toString();
		}
		if (expr instanceof RuntimePathExpression path) {
			String src = emitExpression(path.source());
			return "json_extract_string(" + src + ", '$." + path.member().replace("'", "''") + "')";
		}
		throw new UnsupportedOperationException(
				"Expression kind '" + expr.getClass().getSimpleName() + "' is not natively supported in DuckDB SQL.");
	}

	private String emitUnary(RuntimeUnaryExpression u) {
		String op = emitExpression(u.operand());
		return switch (u.operator()) {
			case POSITIVE -> "(+" + op + ")";
			case NEGATE -> "(-(" + op + "))";
			case NOT -> "(NOT (" + op + "))";
		};
	}

	private String emitBinary(RuntimeBinaryExpression b) {
		String l = emitExpression(b.left());
		String r = emitExpression(b.right());
		return switch (b.operator()) {
			case ADD -> {
				if (b.left().type().kind() == RuntimeTypeKind.STRING
						|| b.right().type().kind() == RuntimeTypeKind.STRING) {
					yield "((" + l + ") || (" + r + "))";
				}
				yield "((" + l + ") + (" + r + "))";
			}
			case SUBTRACT -> "((" + l + ") - (" + r + "))";
			case MULTIPLY -> "((" + l + ") * (" + r + "))";
			case DIVIDE -> "CASE WHEN (" + r + ") = 0 THEN NULL ELSE CAST((" + l + ") AS " + decimalType + ") / CAST(("
					+ r + ") AS " + decimalType + ") END";
			case POWER -> "CAST(POW(CAST((" + l + ") AS DOUBLE), CAST((" + r + ") AS DOUBLE)) AS " + decimalType + ")";
			case EQUAL -> "((" + l + ") IS NOT DISTINCT FROM (" + r + "))";
			case NOT_EQUAL -> "((" + l + ") IS DISTINCT FROM (" + r + "))";
			case LESS -> "((" + l + ") < (" + r + "))";
			case LESS_EQUAL -> "((" + l + ") <= (" + r + "))";
			case GREATER -> "((" + l + ") > (" + r + "))";
			case GREATER_EQUAL -> "((" + l + ") >= (" + r + "))";
			case AND -> "((" + l + ") AND (" + r + "))";
			case OR -> "((" + l + ") OR (" + r + "))";
		};
	}

	private String emitBuiltinCall(RuntimeFunctionCall call) {
		String fn = call.function().trim().toLowerCase(Locale.ROOT);
		List<String> args = call.arguments().stream().map(this::emitExpression).toList();
		return switch (fn) {
			case "not" -> "(NOT (" + args.get(0) + "))";
			case "abs" -> "ABS(" + args.get(0) + ")";
			case "floor" -> "FLOOR(" + args.get(0) + ")";
			case "ceiling" -> "CEIL(" + args.get(0) + ")";
			case "round",
					"round half up" ->
				args.size() >= 2
						? "ROUND(" + args.get(0) + ", CAST(" + args.get(1) + " AS INTEGER))"
						: "ROUND(" + args.get(0) + ")";
			case "min" -> args.size() == 1 ? "LIST_MIN(" + args.get(0) + ")" : "LEAST(" + String.join(", ", args) + ")";
			case "max" ->
				args.size() == 1 ? "LIST_MAX(" + args.get(0) + ")" : "GREATEST(" + String.join(", ", args) + ")";
			case "sum" -> "LIST_SUM(" + args.get(0) + ")";
			case "count" -> "CAST(LEN(" + args.get(0) + ") AS " + decimalType + ")";
			case "mean" -> "LIST_AVG(" + args.get(0) + ")";
			case "string length" -> "CAST(LENGTH(" + args.get(0) + ") AS " + decimalType + ")";
			case "upper case" -> "UPPER(" + args.get(0) + ")";
			case "lower case" -> "LOWER(" + args.get(0) + ")";
			case "contains" -> "CONTAINS(" + args.get(0) + ", " + args.get(1) + ")";
			case "starts with" -> "STARTS_WITH(" + args.get(0) + ", " + args.get(1) + ")";
			case "ends with" -> "ENDS_WITH(" + args.get(0) + ", " + args.get(1) + ")";
			case "substring" -> args.size() >= 3
					? "SUBSTRING(" + args.get(0) + ", CAST(" + args.get(1) + " AS INTEGER), CAST(" + args.get(2)
							+ " AS INTEGER))"
					: "SUBSTRING(" + args.get(0) + ", CAST(" + args.get(1) + " AS INTEGER))";
			case "list contains" -> "LIST_CONTAINS(" + args.get(0) + ", " + args.get(1) + ")";
			case "all" -> "LIST_BOOL_AND(" + args.get(0) + ")";
			case "any" -> "LIST_BOOL_OR(" + args.get(0) + ")";
			default -> throw new UnsupportedOperationException(
					"FEEL built-in '" + call.function() + "' is not yet mapped in DuckDB SQL.");
		};
	}

	private String emitInvocation(RuntimeInvocationExpression inv) {
		if (inv.target().isPresent() && inv.target().get() instanceof RuntimeValueReference ref) {
			RuntimeBkm bkm = bkmBySlot.get(ref.sourceSlot());
			if (bkm != null && bkm.function().isPresent() && bkm.function().get().body().isPresent()
					&& activeBkmSlots.add(ref.sourceSlot())) {
				try {
					RuntimeFunctionDefinition fn = bkm.function().get();
					List<String> boundArgs = new ArrayList<>();
					for (RuntimeExpression arg : inv.positionalArguments()) {
						boundArgs.add("(" + emitExpression(arg) + ")");
					}
					lexicalFrames.push(boundArgs);
					try {
						return emitExpression(fn.body().get());
					} finally {
						lexicalFrames.pop();
					}
				} finally {
					activeBkmSlots.remove(ref.sourceSlot());
				}
			}
		}
		throw new UnsupportedOperationException("Dynamic invocation is not natively supported in DuckDB SQL.");
	}

	private String emitDecisionTable(RuntimeDecisionTable table, RuntimeType resultType) {
		List<String> inputExprs = new ArrayList<>();
		for (RuntimeDecisionTableInput in : table.inputs()) {
			inputExprs.add(emitExpression(in.expression()));
		}

		if (table.hitPolicy() == RuntimeHitPolicy.COLLECT) {
			return emitCollectTable(table, inputExprs, resultType);
		}

		String defaultSql = table.outputs().size() == 1
				? table.outputs().get(0).defaultValue().map(this::emitExpression)
						.orElseGet(() -> nullLiteral(resultType))
				: "NULL";

		if (table.rules().isEmpty()) {
			return defaultSql;
		}

		// Try O(log N) balanced RangeTree optimization for FIRST/UNIQUE single-output
		// tables
		if ((table.hitPolicy() == RuntimeHitPolicy.FIRST || table.hitPolicy() == RuntimeHitPolicy.UNIQUE)
				&& table.outputs().size() == 1) {
			Optional<SqlRangeTreeOptimizer.RangeTreePlan> plan = SqlRangeTreeOptimizer.analyze(table);
			if (plan.isPresent()) {
				List<String> ruleConditions = new ArrayList<>(table.rules().size());
				List<String> ruleOutputs = new ArrayList<>(table.rules().size());
				for (RuntimeDecisionTableRule rule : table.rules()) {
					ruleConditions.add(emitRuleCondition(rule, inputExprs));
					ruleOutputs.add(emitRuleOutput(rule, table));
				}
				return SqlRangeTreeOptimizer.emitSqlBinaryTree(plan.get(), inputExprs.get(0), ruleConditions,
						ruleOutputs, defaultSql, v -> "CAST(" + v.toPlainString() + " AS " + decimalType + ")");
			}
		}

		// Standard CASE WHEN chain (FIRST / UNIQUE / ANY / PRIORITY)
		StringBuilder sb = new StringBuilder("CASE");
		for (RuntimeDecisionTableRule rule : table.rules()) {
			String cond = emitRuleCondition(rule, inputExprs);
			String outExpr = emitRuleOutput(rule, table);
			sb.append(" WHEN ").append(cond).append(" THEN ").append(outExpr);
		}
		sb.append(" ELSE ").append(defaultSql).append(" END");
		return sb.toString();
	}

	private String emitCollectTable(RuntimeDecisionTable table, List<String> inputExprs, RuntimeType resultType) {
		Optional<RuntimeAggregation> aggOpt = table.aggregation();
		if (aggOpt.isPresent()) {
			RuntimeAggregation agg = aggOpt.get();
			List<String> terms = new ArrayList<>();
			for (RuntimeDecisionTableRule rule : table.rules()) {
				String cond = emitRuleCondition(rule, inputExprs);
				String out = emitRuleOutput(rule, table);
				if (agg == RuntimeAggregation.COUNT) {
					terms.add("CASE WHEN (" + cond + ") IS TRUE THEN 1 ELSE 0 END");
				} else {
					terms.add("CASE WHEN (" + cond + ") IS TRUE THEN " + out + " ELSE NULL END");
				}
			}
			if (terms.isEmpty()) {
				return agg == RuntimeAggregation.COUNT ? "CAST(0 AS " + decimalType + ")" : nullLiteral(resultType);
			}
			return switch (agg) {
				case COUNT -> "CAST((" + String.join(" + ", terms) + ") AS " + decimalType + ")";
				case SUM -> "LIST_SUM(LIST_FILTER(LIST_VALUE(" + String.join(", ", terms) + "), x -> x IS NOT NULL))";
				case MIN -> "LIST_MIN(LIST_FILTER(LIST_VALUE(" + String.join(", ", terms) + "), x -> x IS NOT NULL))";
				case MAX -> "LIST_MAX(LIST_FILTER(LIST_VALUE(" + String.join(", ", terms) + "), x -> x IS NOT NULL))";
			};
		}
		List<String> items = new ArrayList<>();
		for (RuntimeDecisionTableRule rule : table.rules()) {
			items.add("CASE WHEN (" + emitRuleCondition(rule, inputExprs) + ") IS TRUE THEN "
					+ emitRuleOutput(rule, table) + " ELSE NULL END");
		}
		return "LIST_FILTER(LIST_VALUE(" + String.join(", ", items) + "), x -> x IS NOT NULL)";
	}

	private String emitRuleCondition(RuntimeDecisionTableRule rule, List<String> inputExprs) {
		List<String> parts = new ArrayList<>();
		for (int i = 0; i < rule.inputEntries().size() && i < inputExprs.size(); i++) {
			RuntimeUnaryTests set = rule.inputEntries().get(i);
			if (set.wildcard()) {
				continue;
			}
			String pred = emitUnaryTests(inputExprs.get(i), set);
			if (!"TRUE".equals(pred)) {
				parts.add("(" + pred + ")");
			}
		}
		return parts.isEmpty() ? "TRUE" : String.join(" AND ", parts);
	}

	private String emitRuleOutput(RuntimeDecisionTableRule rule, RuntimeDecisionTable table) {
		if (rule.outputEntries().size() == 1) {
			return emitExpression(rule.outputEntries().get(0));
		}
		StringJoiner sj = new StringJoiner(", ", "json_object(", ")");
		for (int i = 0; i < rule.outputEntries().size(); i++) {
			String name = table.outputs().get(i).name().orElse("out_" + i);
			sj.add(stringLiteral(name)).add(emitExpression(rule.outputEntries().get(i)));
		}
		return sj.toString();
	}

	private String emitUnaryTests(String target, RuntimeUnaryTests set) {
		if (set.wildcard()) {
			return "TRUE";
		}
		// Fast-path: pure equality list -> SQL IN (...)
		if (set.tests().size() >= 2) {
			List<String> inLiterals = new ArrayList<>(set.tests().size());
			boolean allEq = true;
			for (RuntimeUnaryTest t : set.tests()) {
				if (t instanceof RuntimeComparisonUnaryTest cmp && cmp.operator() == RuntimeUnaryTestOperator.EQUAL) {
					inLiterals.add(emitExpression(cmp.endpoint()));
				} else if (t instanceof RuntimeExpressionUnaryTest et && et.expression() instanceof RuntimeConstant c) {
					inLiterals.add(emitExpression(c));
				} else {
					allEq = false;
					break;
				}
			}
			if (allEq) {
				String inExpr = "((" + target + ") IN (" + String.join(", ", inLiterals) + "))";
				return set.negated() ? "(NOT " + inExpr + ")" : inExpr;
			}
		}

		List<String> clauses = new ArrayList<>();
		for (RuntimeUnaryTest t : set.tests()) {
			clauses.add("(" + emitSingleUnaryTest(target, t) + ")");
		}
		String combined = clauses.isEmpty() ? "FALSE" : String.join(" OR ", clauses);
		return set.negated() ? "(NOT (" + combined + "))" : combined;
	}

	private String emitSingleUnaryTest(String target, RuntimeUnaryTest test) {
		if (test instanceof RuntimeComparisonUnaryTest cmp) {
			String rhs = emitExpression(cmp.endpoint());
			return switch (cmp.operator()) {
				case EQUAL -> "(" + target + ") IS NOT DISTINCT FROM (" + rhs + ")";
				case NOT_EQUAL -> "(" + target + ") IS DISTINCT FROM (" + rhs + ")";
				case LESS -> "(" + target + ") < (" + rhs + ")";
				case LESS_EQUAL -> "(" + target + ") <= (" + rhs + ")";
				case GREATER -> "(" + target + ") > (" + rhs + ")";
				case GREATER_EQUAL -> "(" + target + ") >= (" + rhs + ")";
			};
		}
		if (test instanceof RuntimeRangeUnaryTest rng) {
			RuntimeRangeExpression r = rng.range();
			List<String> bounds = new ArrayList<>();
			r.lower()
					.ifPresent(lo -> bounds
							.add("(" + target + ") " + (r.lowerBoundary() == RuntimeRangeBoundary.CLOSED ? ">=" : ">")
									+ " (" + emitExpression(lo) + ")"));
			r.upper()
					.ifPresent(hi -> bounds
							.add("(" + target + ") " + (r.upperBoundary() == RuntimeRangeBoundary.CLOSED ? "<=" : "<")
									+ " (" + emitExpression(hi) + ")"));
			return bounds.isEmpty() ? "TRUE" : String.join(" AND ", bounds);
		}
		if (test instanceof RuntimeExpressionUnaryTest exprTest) {
			return "(" + target + ") IS NOT DISTINCT FROM (" + emitExpression(exprTest.expression()) + ")";
		}
		return "TRUE";
	}

	private String formatConstant(RuntimeConstant c) {
		return switch (c.kind()) {
			case NULL -> nullLiteral(c.type());
			case BOOLEAN -> Boolean.parseBoolean(c.value()) ? "TRUE" : "FALSE";
			case NUMBER -> "CAST(" + c.value() + " AS " + decimalType + ")";
			case STRING -> stringLiteral(stripQuotes(c.value()));
			case DATE -> "DATE " + stringLiteral(stripQuotes(c.value()));
			case TIME -> "TIME " + stringLiteral(stripQuotes(c.value()));
			case DATE_TIME -> "TIMESTAMP " + stringLiteral(stripQuotes(c.value()));
			default -> stringLiteral(stripQuotes(c.value()));
		};
	}

	private String nullLiteral(RuntimeType type) {
		return "CAST(NULL AS " + DuckDbTypeMapper.toDuckDbType(type, decimalType) + ")";
	}

	private static String stripQuotes(String s) {
		if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
			return s.substring(1, s.length() - 1);
		}
		return s;
	}

	private static String stringLiteral(String raw) {
		return "'" + raw.replace("'", "''") + "'";
	}

	private String resolveLocal(int depth, int slot) {
		int idx = 0;
		for (List<String> frame : lexicalFrames) {
			if (idx == depth) {
				if (slot >= 0 && slot < frame.size()) {
					return frame.get(slot);
				}
				break;
			}
			idx++;
		}
		throw new IllegalStateException("Unresolved local slot depth=" + depth + " slot=" + slot);
	}
}
