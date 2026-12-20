package io.finmsg.dmn.generator.kql;

import io.finmsg.dmn.ir.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;

/**
 * Lowers DMN Runtime IR expressions and decision tables into pure Microsoft KQL
 * scalar expressions preserving exact 128-bit {@code decimal} arithmetic and
 * FEEL three-valued null logic.
 */
final class KqlExpressionEmitter {

	private final Map<Integer, String> slotNames;
	private final Map<Integer, RuntimeBkm> bkmBySlot;
	private final Map<String, RuntimeBkm> bkmByName;
	private final Deque<List<String>> lexicalFrames = new ArrayDeque<>();
	private final Set<Integer> activeBkmSlots = new HashSet<>();

	KqlExpressionEmitter(Map<Integer, String> slotNames, Map<Integer, RuntimeBkm> bkmBySlot) {
		this.slotNames = slotNames;
		this.bkmBySlot = bkmBySlot;
		this.bkmByName = new LinkedHashMap<>();
		for (var entry : bkmBySlot.entrySet()) {
			String name = slotNames.get(entry.getKey());
			if (name != null) {
				this.bkmByName.put(name, entry.getValue());
			}
		}
	}

	String emitDecision(RuntimeDecision decision) {
		if (decision.decisionTable().isPresent()) {
			return emitDecisionTable(decision.decisionTable().get(), decision.type());
		}
		if (decision.expression().isPresent()) {
			return emitExpression(decision.expression().get());
		}
		return KqlTypeMapper.nullLiteral(decision.type());
	}

	String emitExpression(RuntimeExpression expr) {
		if (expr instanceof RuntimeConstant c) {
			return KqlTypeMapper.formatConstant(c);
		}
		if (expr instanceof RuntimeValueReference ref) {
			String colName = slotNames.getOrDefault(ref.sourceSlot(), "slot_" + ref.sourceSlot());
			return KqlTypeMapper.quoteIdentifier(colName);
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
			return "iff((" + emitExpression(iff.condition()) + ") == true, " + emitExpression(iff.thenExpression())
					+ ", " + emitExpression(iff.elseExpression()) + ")";
		}
		if (expr instanceof RuntimeBetweenExpression between) {
			String val = emitExpression(between.value());
			String low = emitExpression(between.lower());
			String high = emitExpression(between.upper());
			return "((" + val + ") >= (" + low + ") and (" + val + ") <= (" + high + "))";
		}
		if (expr instanceof RuntimeInExpression inExpr) {
			String target = emitExpression(inExpr.value());
			return emitUnaryTests(target, inExpr.tests());
		}
		if (expr instanceof RuntimeUnaryTestsExpression utExpr) {
			throw new KqlGenerationException("KQL_STANDALONE_UNARY_TESTS",
					"Standalone unary-tests value without target expression is not supported in KQL.");
		}
		if (expr instanceof RuntimeContextExpression ctx) {
			return emitContext(ctx);
		}
		if (expr instanceof RuntimePathExpression path) {
			String src = emitExpression(path.source());
			String access = "(" + src + ")[" + KqlTypeMapper.stringLiteral(path.member()) + "]";
			return KqlTypeMapper.castDynamicTo(access, path.type());
		}
		if (expr instanceof RuntimeListExpression list) {
			StringJoiner sj = new StringJoiner(", ", "pack_array(", ")");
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
		if (expr instanceof RuntimeFunctionDefinition fn) {
			if (fn.external()) {
				throw new KqlGenerationException("KQL_EXTERNAL_JAVA_UNSUPPORTED",
						"External Java function definitions are not supported in Microsoft KQL.");
			}
			throw new KqlGenerationException("KQL_HIGHER_ORDER_FUNCTION_UNSUPPORTED",
					"Higher-order function values cannot be emitted as KQL column values.");
		}
		if (expr instanceof RuntimeInstanceOfExpression iof) {
			return emitInstanceOf(iof);
		}
		throw new KqlGenerationException("KQL_UNSUPPORTED_EXPRESSION",
				"Expression kind '" + expr.getClass().getSimpleName() + "' is not natively supported in KQL.");
	}

	private String emitUnary(RuntimeUnaryExpression u) {
		String op = emitExpression(u.operand());
		return switch (u.operator()) {
			case POSITIVE -> "(+" + op + ")";
			case NEGATE -> "(-(" + op + "))";
			case NOT -> "iff(isnull(" + op + "), bool(null), not(" + op + "))";
		};
	}

	private String emitBinary(RuntimeBinaryExpression b) {
		String left = emitExpression(b.left());
		String right = emitExpression(b.right());
		return switch (b.operator()) {
			case ADD -> {
				if (b.type().kind() == RuntimeTypeKind.STRING || b.left().type().kind() == RuntimeTypeKind.STRING
						|| b.right().type().kind() == RuntimeTypeKind.STRING) {
					yield "strcat(" + left + ", " + right + ")";
				}
				yield "((" + left + ") + (" + right + "))";
			}
			case SUBTRACT -> "((" + left + ") - (" + right + "))";
			case MULTIPLY -> "((" + left + ") * (" + right + "))";
			case DIVIDE -> "iff((" + right + ") == decimal(0), decimal(null), (" + left + ") / (" + right + "))";
			case POWER -> "todecimal(pow(toreal(" + left + "), toreal(" + right + ")))";
			case EQUAL -> "((" + left + ") == (" + right + "))";
			case NOT_EQUAL -> "((" + left + ") != (" + right + "))";
			case LESS -> "((" + left + ") < (" + right + "))";
			case LESS_EQUAL -> "((" + left + ") <= (" + right + "))";
			case GREATER -> "((" + left + ") > (" + right + "))";
			case GREATER_EQUAL -> "((" + left + ") >= (" + right + "))";
			case AND -> "iff((" + left + ") == false or (" + right + ") == false, false, iff(isnull(" + left
					+ ") or isnull(" + right + "), bool(null), true))";
			case OR -> "iff((" + left + ") == true or (" + right + ") == true, true, iff(isnull(" + left
					+ ") or isnull(" + right + "), bool(null), false))";
		};
	}

	private String emitContext(RuntimeContextExpression ctx) {
		List<String> frame = new ArrayList<>();
		lexicalFrames.push(frame);
		try {
			StringJoiner sj = new StringJoiner(", ", "bag_pack(", ")");
			String finalResult = null;
			for (RuntimeContextEntry entry : ctx.entries()) {
				String val = emitExpression(entry.expression());
				frame.add(val);
				if (entry.name().isEmpty()) {
					finalResult = val;
				} else {
					sj.add(KqlTypeMapper.stringLiteral(entry.name()));
					sj.add(val);
				}
			}
			return finalResult != null ? finalResult : sj.toString();
		} finally {
			lexicalFrames.pop();
		}
	}

	private String emitInstanceOf(RuntimeInstanceOfExpression iof) {
		String val = emitExpression(iof.expression());
		return switch (iof.testedType().kind()) {
			case NUMBER -> "isnotnull(todecimal(" + val + "))";
			case STRING -> "(gettype(" + val + ") == \"string\")";
			case BOOLEAN -> "(gettype(" + val + ") == \"bool\")";
			case DATE, DATE_TIME -> "isnotnull(todatetime(" + val + "))";
			case DURATION, DAYS_TIME_DURATION -> "isnotnull(totimespan(" + val + "))";
			case NULL -> "isnull(" + val + ")";
			case ANY -> "true";
			default -> "(gettype(" + val + ") == \"dynamic\")";
		};
	}

	private String emitBuiltinCall(RuntimeFunctionCall call) {
		String fn = call.function().trim().toLowerCase(Locale.ROOT);
		List<String> args = call.arguments().stream().map(this::emitExpression).toList();
		return switch (fn) {
			case "not" -> "iff(isnull(" + arg(args, 0, fn) + "), bool(null), not(" + arg(args, 0, fn) + "))";
			case "abs" -> "abs(" + arg(args, 0, fn) + ")";
			case "floor" -> "todecimal(floor(toreal(" + arg(args, 0, fn) + ")))";
			case "ceiling" -> "todecimal(ceiling(toreal(" + arg(args, 0, fn) + ")))";
			case "decimal", "round half up", "round half even", "round up", "round down", "round half down" ->
				"round(" + arg(args, 0, fn) + ", toint(" + (args.size() > 1 ? args.get(1) : "0") + "))";
			case "sqrt" -> "todecimal(sqrt(toreal(" + arg(args, 0, fn) + ")))";
			case "exp" -> "todecimal(exp(toreal(" + arg(args, 0, fn) + ")))";
			case "log" -> "todecimal(log(toreal(" + arg(args, 0, fn) + ")))";
			case "modulo" -> "((" + arg(args, 0, fn) + ") % (" + arg(args, 1, fn) + "))";
			case "even" -> "((toint(" + arg(args, 0, fn) + ") % 2) == 0)";
			case "odd" -> "((toint(" + arg(args, 0, fn) + ") % 2) != 0)";
			case "string" -> "tostring(" + arg(args, 0, fn) + ")";
			case "number" -> "todecimal(" + arg(args, 0, fn) + ")";
			case "date", "date and time" -> "todatetime(" + arg(args, 0, fn) + ")";
			case "duration", "day and time duration" -> "totimespan(" + arg(args, 0, fn) + ")";
			case "string length" -> "todecimal(strlen(" + arg(args, 0, fn) + "))";
			case "lower case" -> "tolower(" + arg(args, 0, fn) + ")";
			case "upper case" -> "toupper(" + arg(args, 0, fn) + ")";
			case "contains" -> "((" + arg(args, 0, fn) + ") contains_cs (" + arg(args, 1, fn) + "))";
			case "starts with" -> "((" + arg(args, 0, fn) + ") startswith_cs (" + arg(args, 1, fn) + "))";
			case "ends with" -> "((" + arg(args, 0, fn) + ") endswith_cs (" + arg(args, 1, fn) + "))";
			case "matches" -> "((" + arg(args, 0, fn) + ") matches regex (" + arg(args, 1, fn) + "))";
			case "replace" ->
				"replace_regex(" + arg(args, 0, fn) + ", " + arg(args, 1, fn) + ", " + arg(args, 2, fn) + ")";
			case "split" -> "split(" + arg(args, 0, fn) + ", " + arg(args, 1, fn) + ")";
			case "substring" -> {
				String s = arg(args, 0, fn);
				String start = arg(args, 1, fn);
				if (args.size() >= 3) {
					yield "substring(" + s + ", toint(" + start + ") - 1, toint(" + args.get(2) + "))";
				}
				yield "substring(" + s + ", toint(" + start + ") - 1)";
			}
			case "substring before" -> {
				String s = arg(args, 0, fn);
				String m = arg(args, 1, fn);
				yield "iff(indexof(" + s + ", " + m + ") < 0, \"\", substring(" + s + ", 0, indexof(" + s + ", " + m
						+ ")))";
			}
			case "substring after" -> {
				String s = arg(args, 0, fn);
				String m = arg(args, 1, fn);
				yield "iff(indexof(" + s + ", " + m + ") < 0, \"\", substring(" + s + ", indexof(" + s + ", " + m
						+ ") + strlen(" + m + ")))";
			}
			case "count" -> "todecimal(array_length(" + arg(args, 0, fn) + "))";
			case "list contains" -> "set_has_element(" + arg(args, 0, fn) + ", " + arg(args, 1, fn) + ")";
			case "concatenate" -> "array_concat(" + String.join(", ", args) + ")";
			case "distinct values" -> "set_union(" + arg(args, 0, fn) + ", dynamic([]))";
			case "reverse" -> "array_reverse(" + arg(args, 0, fn) + ")";
			case "min" -> args.size() >= 2 ? "min_of(" + String.join(", ", args) + ")" : arg(args, 0, fn);
			case "max" -> args.size() >= 2 ? "max_of(" + String.join(", ", args) + ")" : arg(args, 0, fn);
			case "sum" -> args.size() >= 2 ? "(" + String.join(" + ", args) + ")" : arg(args, 0, fn);
			case "now" -> "now()";
			case "today" -> "startofday(now())";
			case "is" -> "((" + arg(args, 0, fn) + ") == (" + arg(args, 1, fn) + "))";
			case "get value" -> "(" + arg(args, 0, fn) + ")[" + arg(args, 1, fn) + "]";
			default -> throw new KqlGenerationException("KQL_UNSUPPORTED_BUILTIN",
					"FEEL built-in function '" + call.function() + "' is not natively supported in KQL.");
		};
	}

	private String emitInvocation(RuntimeInvocationExpression inv) {
		if (inv.function().isPresent() && !bkmByName.containsKey(inv.function().get())) {
			List<RuntimeExpression> args = !inv.positionalArguments().isEmpty()
					? inv.positionalArguments()
					: inv.namedArguments().stream().map(RuntimeNamedArgument::expression).toList();
			return emitBuiltinCall(new RuntimeFunctionCall(inv.function().get(), args, inv.type()));
		}
		RuntimeBkm bkm = resolveBkm(inv);
		if (bkm.functionKind() == RuntimeFunctionKind.JAVA) {
			throw new KqlGenerationException("KQL_EXTERNAL_JAVA_UNSUPPORTED",
					"External Java BKM (id=" + bkm.id() + ") is not supported in Microsoft KQL.");
		}
		if (!activeBkmSlots.add(bkm.resultSlot())) {
			throw new KqlGenerationException("KQL_RECURSIVE_BKM",
					"Recursive BKM invocation (id=" + bkm.id() + ") is not supported in Microsoft KQL.");
		}
		try {
			RuntimeFunctionDefinition fn = bkm.function()
					.orElseThrow(() -> new KqlGenerationException("KQL_EMPTY_BKM", "BKM has no function body."));
			RuntimeExpression body = fn.body()
					.orElseThrow(() -> new KqlGenerationException("KQL_EMPTY_BKM", "BKM function body is empty."));
			List<String> boundArgs = bindParameters(fn.parameters(), inv);
			lexicalFrames.push(boundArgs);
			try {
				return emitExpression(body);
			} finally {
				lexicalFrames.pop();
			}
		} finally {
			activeBkmSlots.remove(bkm.resultSlot());
		}
	}

	private RuntimeBkm resolveBkm(RuntimeInvocationExpression inv) {
		if (inv.target().isPresent() && inv.target().get() instanceof RuntimeValueReference ref) {
			RuntimeBkm bkm = bkmBySlot.get(ref.sourceSlot());
			if (bkm != null) {
				return bkm;
			}
		}
		if (inv.function().isPresent()) {
			RuntimeBkm bkm = bkmByName.get(inv.function().get());
			if (bkm != null) {
				return bkm;
			}
		}
		throw new KqlGenerationException("KQL_DYNAMIC_INVOCATION_UNSUPPORTED",
				"Dynamic or unresolved function invocation is not supported in Microsoft KQL.");
	}

	private List<String> bindParameters(List<RuntimeFunctionParameter> params, RuntimeInvocationExpression inv) {
		Map<String, String> named = new LinkedHashMap<>();
		for (RuntimeNamedArgument na : inv.namedArguments()) {
			named.put(na.name(), emitExpression(na.expression()));
		}
		List<String> bound = new ArrayList<>(params.size());
		for (int i = 0; i < params.size(); i++) {
			RuntimeFunctionParameter p = params.get(i);
			if (named.containsKey(p.name())) {
				bound.add(named.get(p.name()));
			} else if (i < inv.positionalArguments().size()) {
				bound.add(emitExpression(inv.positionalArguments().get(i)));
			} else {
				bound.add(KqlTypeMapper.nullLiteral(p.type()));
			}
		}
		return bound;
	}

	private String emitDecisionTable(RuntimeDecisionTable table, RuntimeType decisionType) {
		List<String> inputExprs = table.inputs().stream().map(in -> emitExpression(in.expression())).toList();
		List<RuntimeDecisionTableRule> rules = orderRulesForHitPolicy(table);
		String defaultExpr = emitDefaultOutput(table, decisionType);

		return switch (table.hitPolicy()) {
			case UNIQUE, FIRST, ANY, PRIORITY -> emitCaseTable(table, inputExprs, rules, defaultExpr);
			case COLLECT -> emitCollectTable(table, inputExprs, rules, decisionType);
			case RULE_ORDER, OUTPUT_ORDER -> emitListCollectTable(table, inputExprs, rules);
		};
	}

	private List<RuntimeDecisionTableRule> orderRulesForHitPolicy(RuntimeDecisionTable table) {
		if (table.hitPolicy() != RuntimeHitPolicy.PRIORITY && table.hitPolicy() != RuntimeHitPolicy.OUTPUT_ORDER) {
			return table.rules();
		}
		RuntimeDecisionTableOutput primaryOut = table.outputs().get(0);
		if (primaryOut.allowedValues().isEmpty()) {
			return table.rules();
		}
		List<String> order = new ArrayList<>();
		for (RuntimeUnaryTest ut : primaryOut.allowedValues().get().tests()) {
			if (ut instanceof RuntimeComparisonUnaryTest cut && cut.endpoint() instanceof RuntimeConstant c) {
				order.add(c.value());
			}
		}
		if (order.isEmpty()) {
			return table.rules();
		}
		List<RuntimeDecisionTableRule> sorted = new ArrayList<>(table.rules());
		sorted.sort(Comparator.comparingInt(r -> {
			RuntimeExpression out = r.outputEntries().get(0);
			if (out instanceof RuntimeConstant c) {
				int idx = order.indexOf(c.value());
				return idx >= 0 ? idx : Integer.MAX_VALUE;
			}
			return Integer.MAX_VALUE;
		}));
		return sorted;
	}

	private String emitCaseTable(RuntimeDecisionTable table, List<String> inputExprs,
			List<RuntimeDecisionTableRule> rules, String defaultExpr) {
		if (rules.isEmpty()) {
			return defaultExpr;
		}
		StringBuilder sb = new StringBuilder("case(");
		for (RuntimeDecisionTableRule rule : rules) {
			String cond = emitRuleCondition(inputExprs, rule);
			String out = emitRuleOutput(table, rule);
			sb.append(cond).append(", ").append(out).append(", ");
		}
		sb.append(defaultExpr).append(")");
		return sb.toString();
	}

	private String emitCollectTable(RuntimeDecisionTable table, List<String> inputExprs,
			List<RuntimeDecisionTableRule> rules, RuntimeType decisionType) {
		Optional<RuntimeAggregation> agg = table.aggregation();
		if (agg.isEmpty()) {
			return emitListCollectTable(table, inputExprs, rules);
		}
		return switch (agg.get()) {
			case SUM -> {
				if (rules.isEmpty()) {
					yield "decimal(0)";
				}
				StringJoiner sj = new StringJoiner(" + ", "(", ")");
				for (RuntimeDecisionTableRule rule : rules) {
					sj.add("iff(" + emitRuleCondition(inputExprs, rule) + ", " + emitRuleOutput(table, rule)
							+ ", decimal(0))");
				}
				yield sj.toString();
			}
			case COUNT -> {
				if (rules.isEmpty()) {
					yield "decimal(0)";
				}
				StringJoiner sj = new StringJoiner(" + ", "(", ")");
				for (RuntimeDecisionTableRule rule : rules) {
					sj.add("iff(" + emitRuleCondition(inputExprs, rule) + ", decimal(1), decimal(0))");
				}
				yield sj.toString();
			}
			case MIN -> emitMinMaxCollect("min_of", table, inputExprs, rules, decisionType);
			case MAX -> emitMinMaxCollect("max_of", table, inputExprs, rules, decisionType);
		};
	}

	private String emitMinMaxCollect(String kqlFn, RuntimeDecisionTable table, List<String> inputExprs,
			List<RuntimeDecisionTableRule> rules, RuntimeType decisionType) {
		if (rules.isEmpty()) {
			return KqlTypeMapper.nullLiteral(decisionType);
		}
		String nullLit = KqlTypeMapper.nullLiteral(decisionType);
		if (rules.size() == 1) {
			RuntimeDecisionTableRule r = rules.get(0);
			return "iff(" + emitRuleCondition(inputExprs, r) + ", " + emitRuleOutput(table, r) + ", " + nullLit + ")";
		}
		StringJoiner sj = new StringJoiner(", ", kqlFn + "(", ")");
		for (RuntimeDecisionTableRule rule : rules) {
			sj.add("iff(" + emitRuleCondition(inputExprs, rule) + ", " + emitRuleOutput(table, rule) + ", " + nullLit
					+ ")");
		}
		return sj.toString();
	}

	private String emitListCollectTable(RuntimeDecisionTable table, List<String> inputExprs,
			List<RuntimeDecisionTableRule> rules) {
		if (rules.isEmpty()) {
			return "dynamic([])";
		}
		if (rules.size() == 1) {
			RuntimeDecisionTableRule r = rules.get(0);
			return "iff(" + emitRuleCondition(inputExprs, r) + ", pack_array(" + emitRuleOutput(table, r)
					+ "), dynamic([]))";
		}
		StringJoiner sj = new StringJoiner(", ", "array_concat(", ")");
		for (RuntimeDecisionTableRule rule : rules) {
			sj.add("iff(" + emitRuleCondition(inputExprs, rule) + ", pack_array(" + emitRuleOutput(table, rule)
					+ "), dynamic([]))");
		}
		return sj.toString();
	}

	private String emitRuleCondition(List<String> inputExprs, RuntimeDecisionTableRule rule) {
		List<String> conjuncts = new ArrayList<>();
		for (int i = 0; i < inputExprs.size(); i++) {
			RuntimeUnaryTests ut = rule.inputEntries().get(i);
			if (ut.wildcard()) {
				continue;
			}
			conjuncts.add(emitUnaryTests(inputExprs.get(i), ut));
		}
		if (conjuncts.isEmpty()) {
			return "true";
		}
		if (conjuncts.size() == 1) {
			return conjuncts.get(0);
		}
		return "(" + String.join(" and ", conjuncts) + ")";
	}

	private String emitUnaryTests(String targetExpr, RuntimeUnaryTests tests) {
		if (tests.wildcard()) {
			return "true";
		}
		List<String> disjuncts = new ArrayList<>();
		for (RuntimeUnaryTest ut : tests.tests()) {
			disjuncts.add(emitSingleUnaryTest(targetExpr, ut));
		}
		String combined = disjuncts.isEmpty()
				? "false"
				: (disjuncts.size() == 1 ? disjuncts.get(0) : "(" + String.join(" or ", disjuncts) + ")");
		return tests.negated() ? "not(" + combined + ")" : combined;
	}

	private String emitSingleUnaryTest(String targetExpr, RuntimeUnaryTest ut) {
		if (ut instanceof RuntimeComparisonUnaryTest cmp) {
			String ep = emitExpression(cmp.endpoint());
			String op = switch (cmp.operator()) {
				case EQUAL -> "==";
				case NOT_EQUAL -> "!=";
				case LESS -> "<";
				case LESS_EQUAL -> "<=";
				case GREATER -> ">";
				case GREATER_EQUAL -> ">=";
			};
			return "((" + targetExpr + ") " + op + " (" + ep + "))";
		}
		if (ut instanceof RuntimeRangeUnaryTest rangeUt) {
			RuntimeRangeExpression r = rangeUt.range();
			List<String> bounds = new ArrayList<>();
			if (r.lower().isPresent()) {
				String op = r.lowerBoundary() == RuntimeRangeBoundary.CLOSED ? ">=" : ">";
				bounds.add("((" + targetExpr + ") " + op + " (" + emitExpression(r.lower().get()) + "))");
			}
			if (r.upper().isPresent()) {
				String op = r.upperBoundary() == RuntimeRangeBoundary.CLOSED ? "<=" : "<";
				bounds.add("((" + targetExpr + ") " + op + " (" + emitExpression(r.upper().get()) + "))");
			}
			return bounds.isEmpty() ? "true" : "(" + String.join(" and ", bounds) + ")";
		}
		if (ut instanceof RuntimeExpressionUnaryTest exprUt) {
			RuntimeExpression inner = exprUt.expression();
			boolean usesPlaceholder = containsPlaceholderLocal(inner, 0);
			lexicalFrames.push(List.of(targetExpr));
			try {
				String emitted = emitExpression(inner);
				if (usesPlaceholder) {
					return "((" + emitted + ") == true)";
				}
				return "((" + targetExpr + ") == (" + emitted + "))";
			} finally {
				lexicalFrames.pop();
			}
		}
		throw new KqlGenerationException("KQL_UNSUPPORTED_UNARY_TEST",
				"Unsupported unary test kind: " + ut.getClass().getSimpleName());
	}

	private String emitRuleOutput(RuntimeDecisionTable table, RuntimeDecisionTableRule rule) {
		if (table.outputs().size() == 1) {
			return emitExpression(rule.outputEntries().get(0));
		}
		StringJoiner sj = new StringJoiner(", ", "bag_pack(", ")");
		for (int i = 0; i < table.outputs().size(); i++) {
			String col = table.outputs().get(i).name().orElse("output_" + i);
			sj.add(KqlTypeMapper.stringLiteral(col));
			sj.add(emitExpression(rule.outputEntries().get(i)));
		}
		return sj.toString();
	}

	private String emitDefaultOutput(RuntimeDecisionTable table, RuntimeType decisionType) {
		if (table.outputs().size() == 1) {
			Optional<RuntimeExpression> def = table.outputs().get(0).defaultValue();
			return def.map(this::emitExpression).orElseGet(() -> KqlTypeMapper.nullLiteral(decisionType));
		}
		boolean anyDefault = table.outputs().stream().anyMatch(o -> o.defaultValue().isPresent());
		if (!anyDefault) {
			return "dynamic(null)";
		}
		StringJoiner sj = new StringJoiner(", ", "bag_pack(", ")");
		for (int i = 0; i < table.outputs().size(); i++) {
			RuntimeDecisionTableOutput out = table.outputs().get(i);
			String col = out.name().orElse("output_" + i);
			sj.add(KqlTypeMapper.stringLiteral(col));
			sj.add(out.defaultValue().map(this::emitExpression).orElseGet(() -> KqlTypeMapper.nullLiteral(out.type())));
		}
		return sj.toString();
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
		throw new KqlGenerationException("KQL_UNRESOLVED_LOCAL",
				"Unresolved lexical local reference (depth=" + depth + ", slot=" + slot + ").");
	}

	private static boolean containsPlaceholderLocal(RuntimeExpression expr, int depth) {
		if (expr instanceof RuntimeLocalReference local) {
			return local.lexicalDepth() == depth && local.localSlot() == 0;
		}
		if (expr instanceof RuntimeUnaryExpression u) {
			return containsPlaceholderLocal(u.operand(), depth);
		}
		if (expr instanceof RuntimeBinaryExpression b) {
			return containsPlaceholderLocal(b.left(), depth) || containsPlaceholderLocal(b.right(), depth);
		}
		if (expr instanceof RuntimeConditionalExpression iff) {
			return containsPlaceholderLocal(iff.condition(), depth)
					|| containsPlaceholderLocal(iff.thenExpression(), depth)
					|| containsPlaceholderLocal(iff.elseExpression(), depth);
		}
		if (expr instanceof RuntimeBetweenExpression bw) {
			return containsPlaceholderLocal(bw.value(), depth) || containsPlaceholderLocal(bw.lower(), depth)
					|| containsPlaceholderLocal(bw.upper(), depth);
		}
		if (expr instanceof RuntimeFunctionCall call) {
			return call.arguments().stream().anyMatch(a -> containsPlaceholderLocal(a, depth));
		}
		if (expr instanceof RuntimeInvocationExpression inv) {
			return inv.positionalArguments().stream().anyMatch(a -> containsPlaceholderLocal(a, depth))
					|| inv.namedArguments().stream().anyMatch(a -> containsPlaceholderLocal(a.expression(), depth));
		}
		if (expr instanceof RuntimePathExpression p) {
			return containsPlaceholderLocal(p.source(), depth);
		}
		if (expr instanceof RuntimeListExpression list) {
			return list.elements().stream().anyMatch(e -> containsPlaceholderLocal(e, depth));
		}
		if (expr instanceof RuntimeContextExpression ctx) {
			return ctx.entries().stream().anyMatch(e -> containsPlaceholderLocal(e.expression(), depth + 1));
		}
		return false;
	}

	private static String arg(List<String> args, int index, String fnName) {
		if (index >= args.size()) {
			throw new KqlGenerationException("KQL_INVALID_ARITY",
					"FEEL built-in '" + fnName + "' requires at least " + (index + 1) + " argument(s).");
		}
		return args.get(index);
	}
}
