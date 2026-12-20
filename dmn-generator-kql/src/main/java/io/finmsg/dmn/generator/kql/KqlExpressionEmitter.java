package io.finmsg.dmn.generator.kql;

import io.finmsg.dmn.ir.*;
import io.finmsg.dmn.ir.sql.SqlRangeTreeOptimizer;
import io.finmsg.dmn.runtime.ExternalJavaPolicy;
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
	private final Map<Integer, Map<String, RuntimeFunctionDefinition>> contextFunctionsBySlot;
	private final ExternalJavaPolicy externalJavaPolicy;
	private final Deque<List<String>> lexicalFrames = new ArrayDeque<>();
	private final Deque<Map<Integer, RuntimeFunctionDefinition>> localFunctionFrames = new ArrayDeque<>();
	private final Set<Integer> activeBkmSlots = new HashSet<>();

	KqlExpressionEmitter(Map<Integer, String> slotNames, Map<Integer, RuntimeBkm> bkmBySlot,
			Map<Integer, Map<String, RuntimeFunctionDefinition>> contextFunctionsBySlot,
			ExternalJavaPolicy externalJavaPolicy) {
		this.slotNames = slotNames;
		this.bkmBySlot = bkmBySlot;
		this.contextFunctionsBySlot = contextFunctionsBySlot;
		this.externalJavaPolicy = externalJavaPolicy;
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
		if (expr instanceof RuntimeRelationExpression rel) {
			return emitRelation(rel);
		}
		if (expr instanceof RuntimeFilterExpression filter) {
			return emitFilter(filter);
		}
		if (expr instanceof RuntimeForExpression forExpr) {
			return emitFor(forExpr);
		}
		if (expr instanceof RuntimeQuantifiedExpression quant) {
			return emitQuantified(quant);
		}
		if (expr instanceof RuntimeDescendantExpression desc) {
			return "(" + emitExpression(desc.source()) + ")[" + KqlTypeMapper.stringLiteral(desc.member()) + "]";
		}
		if (expr instanceof RuntimeRangeExpression range) {
			return "bag_pack(\"start\", " + range.lower().map(this::emitExpression).orElse("dynamic(null)")
					+ ", \"end\", " + range.upper().map(this::emitExpression).orElse("dynamic(null)")
					+ ", \"startIncluded\", " + (range.lowerBoundary() == RuntimeRangeBoundary.CLOSED)
					+ ", \"endIncluded\", " + (range.upperBoundary() == RuntimeRangeBoundary.CLOSED) + ")";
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
		Map<Integer, RuntimeFunctionDefinition> fnFrame = new LinkedHashMap<>();
		lexicalFrames.push(frame);
		localFunctionFrames.push(fnFrame);
		try {
			StringJoiner sj = new StringJoiner(", ", "bag_pack(", ")");
			String finalResult = null;
			for (int i = 0; i < ctx.entries().size(); i++) {
				RuntimeContextEntry entry = ctx.entries().get(i);
				int slot = entry.localSlot() >= 0 ? entry.localSlot() : i;
				while (frame.size() <= slot) {
					frame.add("dynamic(null)");
				}
				if (entry.expression() instanceof RuntimeFunctionDefinition fnDef) {
					fnFrame.put(slot, fnDef);
					frame.set(slot, "dynamic(null)");
					continue;
				}
				String val = emitExpression(entry.expression());
				frame.set(slot, val);
				if (entry.name().isEmpty()) {
					finalResult = val;
				} else {
					sj.add(KqlTypeMapper.stringLiteral(entry.name()));
					sj.add(val);
				}
			}
			return finalResult != null ? finalResult : sj.toString();
		} finally {
			localFunctionFrames.pop();
			lexicalFrames.pop();
		}
	}

	private String emitRelation(RuntimeRelationExpression rel) {
		if (rel.rows().isEmpty()) {
			return "dynamic([])";
		}
		StringJoiner rows = new StringJoiner(", ", "pack_array(", ")");
		for (List<RuntimeExpression> row : rel.rows()) {
			StringJoiner bag = new StringJoiner(", ", "bag_pack(", ")");
			for (int c = 0; c < rel.columns().size(); c++) {
				bag.add(KqlTypeMapper.stringLiteral(rel.columns().get(c).name()));
				bag.add(emitExpression(row.get(c)));
			}
			rows.add(bag.toString());
		}
		return rows.toString();
	}

	private String emitFilter(RuntimeFilterExpression filter) {
		String src = emitExpression(filter.source());
		if (filter.filter().type().kind() == RuntimeTypeKind.NUMBER) {
			String idx = emitExpression(filter.filter());
			return "iff(toint(" + idx + ") > 0, (" + src + ")[toint(" + idx + ") - 1], iff(toint(" + idx + ") < 0, ("
					+ src + ")[array_length(" + src + ") + toint(" + idx + ")], dynamic(null)))";
		}
		List<String> frame = new ArrayList<>();
		int slot = Math.max(0, filter.localSlot());
		while (frame.size() <= slot) {
			frame.add("__item");
		}
		lexicalFrames.push(frame);
		localFunctionFrames.push(Map.of());
		try {
			String pred = emitExpression(filter.filter());
			return "toscalar(print __arr = " + src + " | mv-expand __item = __arr | where (" + pred
					+ ") == true | summarize make_list(__item))";
		} finally {
			localFunctionFrames.pop();
			lexicalFrames.pop();
		}
	}

	private String emitFor(RuntimeForExpression forExpr) {
		List<String> frame = new ArrayList<>();
		int maxSlot = Math.max(0, forExpr.partialSlot());
		for (RuntimeIteration it : forExpr.iterations()) {
			maxSlot = Math.max(maxSlot, it.localSlot());
		}
		while (frame.size() <= maxSlot) {
			frame.add("__el_" + frame.size());
		}
		StringBuilder pipe = new StringBuilder("toscalar(print _one = 1");
		for (int i = 0; i < forExpr.iterations().size(); i++) {
			RuntimeIteration it = forExpr.iterations().get(i);
			String varName = "__el_" + it.localSlot();
			frame.set(it.localSlot(), varName);
			if (it.end().isPresent()) {
				String start = emitExpression(it.source());
				String end = emitExpression(it.end().get());
				pipe.append(" | mv-expand ").append(varName).append(" = range(tolong(").append(start)
						.append("), tolong(").append(end).append("), 1)");
			} else {
				String src = emitExpression(it.source());
				pipe.append(" | mv-expand ").append(varName).append(" = ").append(src);
			}
		}
		lexicalFrames.push(frame);
		localFunctionFrames.push(Map.of());
		try {
			String resExpr = emitExpression(forExpr.result());
			pipe.append(" | summarize make_list(").append(resExpr).append("))");
			return pipe.toString();
		} finally {
			localFunctionFrames.pop();
			lexicalFrames.pop();
		}
	}

	private String emitQuantified(RuntimeQuantifiedExpression quant) {
		List<String> frame = new ArrayList<>();
		int maxSlot = 0;
		for (RuntimeQuantifiedBinding b : quant.bindings()) {
			maxSlot = Math.max(maxSlot, b.localSlot());
		}
		while (frame.size() <= maxSlot) {
			frame.add("__q_" + frame.size());
		}
		StringBuilder pipe = new StringBuilder("toscalar(print _one = 1");
		for (RuntimeQuantifiedBinding b : quant.bindings()) {
			String varName = "__q_" + b.localSlot();
			frame.set(b.localSlot(), varName);
			String src = emitExpression(b.source());
			pipe.append(" | mv-expand ").append(varName).append(" = ").append(src);
		}
		lexicalFrames.push(frame);
		localFunctionFrames.push(Map.of());
		try {
			String cond = emitExpression(quant.satisfies());
			if (quant.quantifier() == RuntimeQuantifier.SOME) {
				pipe.append(" | summarize _res = countif((").append(cond).append(") == true) > 0)");
			} else {
				pipe.append(" | summarize _res = countif((").append(cond).append(") != true) == 0)");
			}
			return pipe.toString();
		} finally {
			localFunctionFrames.pop();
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
		if ("sort".equals(fn) && call.arguments().size() >= 2
				&& call.arguments().get(1) instanceof RuntimeFunctionDefinition cmpFn) {
			return emitSortWithComparator(emitExpression(call.arguments().get(0)), cmpFn);
		}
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
			case "append" -> {
				StringJoiner extra = new StringJoiner(", ", "pack_array(", ")");
				for (int i = 1; i < args.size(); i++) {
					extra.add(args.get(i));
				}
				yield "array_concat(" + arg(args, 0, fn) + ", " + extra + ")";
			}
			case "flatten" -> "toscalar(print __a = " + arg(args, 0, fn)
					+ " | mv-expand __x = __a | mv-expand __y = iff(gettype(__x) == \"array\", __x, pack_array(__x)) | summarize make_list(__y))";
			case "sublist" -> {
				String l = arg(args, 0, fn);
				String start = arg(args, 1, fn);
				if (args.size() >= 3) {
					yield "array_slice(" + l + ", toint(" + start + ") - 1, toint(" + start + ") - 2 + toint("
							+ args.get(2) + "))";
				}
				yield "array_slice(" + l + ", toint(" + start + ") - 1, -1)";
			}
			case "remove" -> {
				String l = arg(args, 0, fn);
				String pos = arg(args, 1, fn);
				yield "array_concat(iff(toint(" + pos + ") <= 1, dynamic([]), array_slice(" + l + ", 0, toint(" + pos
						+ ") - 2)), array_slice(" + l + ", toint(" + pos + "), -1))";
			}
			case "insert before" -> {
				String l = arg(args, 0, fn);
				String pos = arg(args, 1, fn);
				String item = arg(args, 2, fn);
				yield "array_concat(iff(toint(" + pos + ") <= 1, dynamic([]), array_slice(" + l + ", 0, toint(" + pos
						+ ") - 2)), pack_array(" + item + "), array_slice(" + l + ", toint(" + pos + ") - 1, -1))";
			}
			case "list replace" -> {
				String l = arg(args, 0, fn);
				String pos = arg(args, 1, fn);
				String item = arg(args, 2, fn);
				yield "array_concat(iff(toint(" + pos + ") <= 1, dynamic([]), array_slice(" + l + ", 0, toint(" + pos
						+ ") - 2)), pack_array(" + item + "), array_slice(" + l + ", toint(" + pos + "), -1))";
			}
			case "index of" -> "toscalar(print __a = " + arg(args, 0, fn)
					+ " | mv-expand with_itemindex=__idx __v = __a | where __v == " + arg(args, 1, fn)
					+ " | summarize make_list(todecimal(__idx + 1)))";
			case "distinct values" -> "set_union(" + arg(args, 0, fn) + ", dynamic([]))";
			case "union" -> "set_union(" + String.join(", ", args) + ")";
			case "reverse" -> "array_reverse(" + arg(args, 0, fn) + ")";
			case "sort" -> "array_sort_asc(" + arg(args, 0, fn) + ")";
			case "string join" ->
				"strcat_array(" + arg(args, 0, fn) + ", " + (args.size() > 1 ? args.get(1) : "\"\"") + ")";
			case "mean" -> "todecimal(series_stats_dynamic(" + arg(args, 0, fn) + ").avg)";
			case "median" -> "toscalar(print __a = " + arg(args, 0, fn)
					+ " | mv-expand __v = __a | summarize todecimal(percentile(toreal(__v), 50)))";
			case "stddev" -> "todecimal(series_stats_dynamic(" + arg(args, 0, fn) + ").stdev)";
			case "all" -> "toscalar(print __a = " + arg(args, 0, fn)
					+ " | mv-expand __v = __a | summarize countif(__v == false) == 0)";
			case "any" -> "toscalar(print __a = " + arg(args, 0, fn)
					+ " | mv-expand __v = __a | summarize countif(__v == true) > 0)";
			case "min" -> args.size() >= 2
					? "min_of(" + String.join(", ", args) + ")"
					: "todecimal(series_stats_dynamic(" + arg(args, 0, fn) + ").min)";
			case "max" -> args.size() >= 2
					? "max_of(" + String.join(", ", args) + ")"
					: "todecimal(series_stats_dynamic(" + arg(args, 0, fn) + ").max)";
			case "sum" -> args.size() >= 2
					? "(" + String.join(" + ", args) + ")"
					: "toscalar(print __a = " + arg(args, 0, fn)
							+ " | mv-expand __v = __a | summarize sum(todecimal(__v)))";
			case "product" -> "toscalar(print __a = " + arg(args, 0, fn)
					+ " | mv-expand __v = __a | summarize todecimal(exp(sum(log(toreal(__v))))))";
			case "time" -> args.size() == 1
					? "tostring(" + arg(args, 0, fn) + ")"
					: "strcat(" + String.join(", \":\", ", args) + ")";
			case "years and months duration" ->
				"strcat(\"P\", toint(datetime_diff('month', todatetime(" + arg(args, 1, fn) + "), todatetime("
						+ arg(args, 0, fn) + ")) / 12), \"Y\", toint(datetime_diff('month', todatetime("
						+ arg(args, 1, fn) + "), todatetime(" + arg(args, 0, fn) + ")) % 12), \"M\")";
			case "day of year" -> "todecimal(dayofyear(todatetime(" + arg(args, 0, fn) + ")))";
			case "day of week" -> {
				String d = "dayofweek(todatetime(" + arg(args, 0, fn) + "))";
				yield "case(" + d + " == 0d, \"Sunday\", " + d + " == 1d, \"Monday\", " + d + " == 2d, \"Tuesday\", "
						+ d + " == 3d, \"Wednesday\", " + d + " == 4d, \"Thursday\", " + d + " == 5d, \"Friday\", " + d
						+ " == 6d, \"Saturday\", tostring(dynamic(null)))";
			}
			case "month of year" -> {
				String m = "monthofyear(todatetime(" + arg(args, 0, fn) + "))";
				yield "case(" + m + " == 1, \"January\", " + m + " == 2, \"February\", " + m + " == 3, \"March\", " + m
						+ " == 4, \"April\", " + m + " == 5, \"May\", " + m + " == 6, \"June\", " + m
						+ " == 7, \"July\", " + m + " == 8, \"August\", " + m + " == 9, \"September\", " + m
						+ " == 10, \"October\", " + m + " == 11, \"November\", " + m
						+ " == 12, \"December\", tostring(dynamic(null)))";
			}
			case "week of year" -> "todecimal(week_of_year(todatetime(" + arg(args, 0, fn) + ")))";
			case "now" -> "now()";
			case "today" -> "startofday(now())";
			case "is" -> "((" + arg(args, 0, fn) + ") == (" + arg(args, 1, fn) + "))";
			case "get value" -> "(" + arg(args, 0, fn) + ")[" + arg(args, 1, fn) + "]";
			case "context put" ->
				"bag_merge(" + arg(args, 0, fn) + ", bag_pack(" + arg(args, 1, fn) + ", " + arg(args, 2, fn) + "))";
			case "context merge" -> "bag_merge(" + String.join(", ", args) + ")";
			case "get entries" -> "toscalar(print __c = " + arg(args, 0, fn)
					+ " | mv-expand __k = bag_keys(__c) | summarize make_list(bag_pack(\"key\", tostring(__k), \"value\", __c[tostring(__k)])))";
			default -> throw new KqlGenerationException("KQL_UNSUPPORTED_BUILTIN",
					"FEEL built-in function '" + call.function() + "' is not natively supported in KQL.");
		};
	}

	private String emitSortWithComparator(String listExpr, RuntimeFunctionDefinition cmpFn) {
		Optional<RuntimeExpression> bodyOpt = cmpFn.body();
		if (bodyOpt.isPresent() && bodyOpt.get() instanceof RuntimeBinaryExpression bin) {
			boolean desc = bin.operator() == RuntimeBinaryOperator.GREATER
					|| bin.operator() == RuntimeBinaryOperator.GREATER_EQUAL;
			if (bin.left() instanceof RuntimePathExpression path) {
				return "toscalar(print __a = " + listExpr + " | mv-expand __v = __a | order by __v["
						+ KqlTypeMapper.stringLiteral(path.member()) + "] " + (desc ? "desc" : "asc")
						+ " | summarize make_list(__v))";
			}
			return desc ? "array_sort_desc(" + listExpr + ")" : "array_sort_asc(" + listExpr + ")";
		}
		return "array_sort_asc(" + listExpr + ")";
	}

	private String emitInvocation(RuntimeInvocationExpression inv) {
		if (inv.target().isPresent() && inv.target().get() instanceof RuntimeLocalReference localRef) {
			RuntimeFunctionDefinition localFn = resolveLocalFunction(localRef.lexicalDepth(), localRef.localSlot());
			if (localFn != null) {
				return emitFunctionDefinitionInvocation(localFn, inv);
			}
		}
		if (inv.target().isPresent() && inv.target().get() instanceof RuntimePathExpression pathTarget) {
			RuntimeFunctionDefinition ctxFn = resolvePathFunction(pathTarget);
			if (ctxFn != null) {
				return emitFunctionDefinitionInvocation(ctxFn, inv);
			}
		}
		if (inv.target().isPresent() && inv.target().get() instanceof RuntimeFunctionDefinition inlineFn) {
			return emitFunctionDefinitionInvocation(inlineFn, inv);
		}
		if (inv.function().isPresent() && !bkmByName.containsKey(inv.function().get())) {
			List<RuntimeExpression> args = !inv.positionalArguments().isEmpty()
					? inv.positionalArguments()
					: inv.namedArguments().stream().map(RuntimeNamedArgument::expression).toList();
			return emitBuiltinCall(new RuntimeFunctionCall(inv.function().get(), args, inv.type()));
		}
		RuntimeBkm bkm = resolveBkm(inv);
		if (bkm.functionKind() == RuntimeFunctionKind.JAVA) {
			return emitExternalJavaBkm(bkm, inv);
		}
		if (!activeBkmSlots.add(bkm.resultSlot())) {
			throw new KqlGenerationException("KQL_RECURSIVE_BKM",
					"Recursive BKM invocation (id=" + bkm.id() + ") is not supported in Microsoft KQL.");
		}
		try {
			RuntimeFunctionDefinition fn = bkm.function()
					.orElseThrow(() -> new KqlGenerationException("KQL_EMPTY_BKM", "BKM has no function body."));
			return emitFunctionDefinitionInvocation(fn, inv);
		} finally {
			activeBkmSlots.remove(bkm.resultSlot());
		}
	}

	private String emitFunctionDefinitionInvocation(RuntimeFunctionDefinition fn, RuntimeInvocationExpression inv) {
		if (fn.external()) {
			return emitExternalJavaFunction(fn, inv);
		}
		RuntimeExpression body = fn.body()
				.orElseThrow(() -> new KqlGenerationException("KQL_EMPTY_BKM", "Function body is empty."));
		Map<Integer, RuntimeFunctionDefinition> fnParamFrame = new LinkedHashMap<>();
		List<String> boundArgs = bindParameters(fn.parameters(), inv, fnParamFrame);
		lexicalFrames.push(boundArgs);
		localFunctionFrames.push(fnParamFrame);
		try {
			return emitExpression(body);
		} finally {
			localFunctionFrames.pop();
			lexicalFrames.pop();
		}
	}

	private RuntimeFunctionDefinition resolvePathFunction(RuntimePathExpression pathExpr) {
		List<String> segments = new ArrayList<>();
		RuntimeExpression cur = pathExpr;
		while (cur instanceof RuntimePathExpression p) {
			segments.add(0, p.member());
			cur = p.source();
		}
		String joinedPath = String.join(".", segments);
		if (cur instanceof RuntimeValueReference ref) {
			Map<String, RuntimeFunctionDefinition> fns = contextFunctionsBySlot.get(ref.sourceSlot());
			if (fns != null && fns.containsKey(joinedPath)) {
				return fns.get(joinedPath);
			}
		}
		// Fallback: look up by member name in any context function table or BKM
		String leaf = segments.get(segments.size() - 1);
		RuntimeBkm bkm = bkmByName.get(leaf);
		if (bkm != null && bkm.function().isPresent()) {
			return bkm.function().get();
		}
		for (Map<String, RuntimeFunctionDefinition> fns : contextFunctionsBySlot.values()) {
			if (fns.containsKey(joinedPath)) {
				return fns.get(joinedPath);
			}
			if (fns.containsKey(leaf)) {
				return fns.get(leaf);
			}
		}
		return null;
	}

	private String emitExternalJavaBkm(RuntimeBkm bkm, RuntimeInvocationExpression inv) {
		if (bkm.function().isPresent()) {
			return emitExternalJavaFunction(bkm.function().get(), inv);
		}
		throw new KqlGenerationException("KQL_EXTERNAL_JAVA_UNSUPPORTED",
				"External Java BKM (id=" + bkm.id() + ") is not supported in Microsoft KQL.");
	}

	private String emitExternalJavaFunction(RuntimeFunctionDefinition fn, RuntimeInvocationExpression inv) {
		if (externalJavaPolicy == ExternalJavaPolicy.denyAll()) {
			throw new KqlGenerationException("KQL_EXTERNAL_JAVA_UNSUPPORTED",
					"External Java function definitions are not supported in Microsoft KQL.");
		}
		String methodName = extractExternalMethodName(fn.body().orElse(null));
		List<String> args = bindParameters(fn.parameters(), inv);
		if (methodName != null) {
			return switch (methodName) {
				case "cos" -> "todecimal(cos(toreal(" + arg(args, 0, methodName) + ")))";
				case "sin" -> "todecimal(sin(toreal(" + arg(args, 0, methodName) + ")))";
				case "tan" -> "todecimal(tan(toreal(" + arg(args, 0, methodName) + ")))";
				case "abs" -> "abs(" + arg(args, 0, methodName) + ")";
				case "max" -> "max_of(" + String.join(", ", args) + ")";
				case "min" -> "min_of(" + String.join(", ", args) + ")";
				case "sqrt" -> "todecimal(sqrt(toreal(" + arg(args, 0, methodName) + ")))";
				case "pow" -> "todecimal(pow(toreal(" + arg(args, 0, methodName) + "), toreal("
						+ arg(args, 1, methodName) + ")))";
				case "exp" -> "todecimal(exp(toreal(" + arg(args, 0, methodName) + ")))";
				case "log" -> "todecimal(log(toreal(" + arg(args, 0, methodName) + ")))";
				case "floor" -> "todecimal(floor(toreal(" + arg(args, 0, methodName) + ")))";
				case "ceil" -> "todecimal(ceiling(toreal(" + arg(args, 0, methodName) + ")))";
				default -> throw new KqlGenerationException("KQL_EXTERNAL_JAVA_UNSUPPORTED",
						"External Java method '" + methodName + "' is not natively supported in Microsoft KQL.");
			};
		}
		throw new KqlGenerationException("KQL_EXTERNAL_JAVA_UNSUPPORTED",
				"External Java function definitions are not supported in Microsoft KQL.");
	}

	private static String extractExternalMethodName(RuntimeExpression body) {
		if (body instanceof RuntimeContextExpression ctx) {
			for (RuntimeContextEntry entry : ctx.entries()) {
				if ("java".equals(entry.name()) && entry.expression() instanceof RuntimeContextExpression javaCtx) {
					for (RuntimeContextEntry je : javaCtx.entries()) {
						if ("method signature".equals(je.name()) && je.expression() instanceof RuntimeConstant c) {
							String sig = c.value();
							int paren = sig.indexOf('(');
							return paren > 0 ? sig.substring(0, paren).trim() : sig.trim();
						}
					}
				}
			}
		}
		return null;
	}

	private RuntimeFunctionDefinition resolveLocalFunction(int depth, int slot) {
		int idx = 0;
		for (Map<Integer, RuntimeFunctionDefinition> frame : localFunctionFrames) {
			if (idx == depth) {
				return frame.get(slot);
			}
			idx++;
		}
		return null;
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
		return bindParameters(params, inv, new LinkedHashMap<>());
	}

	private List<String> bindParameters(List<RuntimeFunctionParameter> params, RuntimeInvocationExpression inv,
			Map<Integer, RuntimeFunctionDefinition> fnParamFrame) {
		Map<String, RuntimeExpression> namedExprs = new LinkedHashMap<>();
		for (RuntimeNamedArgument na : inv.namedArguments()) {
			namedExprs.put(na.name(), na.expression());
		}
		int maxSlot = params.size();
		for (RuntimeFunctionParameter p : params) {
			maxSlot = Math.max(maxSlot, p.localSlot() + 1);
		}
		List<String> bound = new ArrayList<>(maxSlot);
		for (int i = 0; i < maxSlot; i++) {
			bound.add("dynamic(null)");
		}
		for (int i = 0; i < params.size(); i++) {
			RuntimeFunctionParameter p = params.get(i);
			int slot = p.localSlot() >= 0 ? p.localSlot() : i;
			RuntimeExpression argExpr = null;
			if (namedExprs.containsKey(p.name())) {
				argExpr = namedExprs.get(p.name());
			} else if (i < inv.positionalArguments().size()) {
				argExpr = inv.positionalArguments().get(i);
			}
			if (argExpr == null) {
				bound.set(slot, KqlTypeMapper.nullLiteral(p.type()));
			} else if (argExpr instanceof RuntimeFunctionDefinition fnArg) {
				fnParamFrame.put(slot, fnArg);
				bound.set(slot, "dynamic(null)");
			} else if (argExpr instanceof RuntimeValueReference ref && bkmBySlot.containsKey(ref.sourceSlot())
					&& bkmBySlot.get(ref.sourceSlot()).function().isPresent()) {
				fnParamFrame.put(slot, bkmBySlot.get(ref.sourceSlot()).function().get());
				bound.set(slot, "dynamic(null)");
			} else if (argExpr instanceof RuntimeLocalReference localRef
					&& resolveLocalFunction(localRef.lexicalDepth(), localRef.localSlot()) != null) {
				fnParamFrame.put(slot, resolveLocalFunction(localRef.lexicalDepth(), localRef.localSlot()));
				bound.set(slot, "dynamic(null)");
			} else {
				bound.set(slot, emitExpression(argExpr));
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
		if (table.hitPolicy() != RuntimeHitPolicy.PRIORITY) {
			var rangePlan = SqlRangeTreeOptimizer.analyze(table);
			if (rangePlan.isPresent()) {
				List<String> ruleConditions = new ArrayList<>(rules.size());
				List<String> ruleOutputs = new ArrayList<>(rules.size());
				for (RuntimeDecisionTableRule rule : rules) {
					ruleConditions.add(emitRuleCondition(inputExprs, rule));
					ruleOutputs.add(emitRuleOutput(table, rule));
				}
				return SqlRangeTreeOptimizer.emitKqlBinaryTree(rangePlan.get(), inputExprs.get(0), ruleConditions,
						ruleOutputs, defaultExpr, v -> "decimal(" + v.toPlainString() + ")");
			}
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
		// SQL-OPT-02 / KQL perf: lower multi-value constant equality lists ("US", "CA",
		// "GB") into Kusto's native vectorized hash-set `in (...)` / `!in (...)` probe.
		if (tests.tests().size() >= 2) {
			List<String> inLiterals = tryExtractConstantEqualitySet(tests.tests());
			if (inLiterals != null) {
				String op = tests.negated() ? " !in (" : " in (";
				return "((" + targetExpr + ")" + op + String.join(", ", inLiterals) + ")";
			}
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

	private List<String> tryExtractConstantEqualitySet(List<RuntimeUnaryTest> tests) {
		RuntimeConstantKind uniformKind = null;
		List<String> literals = new ArrayList<>(tests.size());
		for (RuntimeUnaryTest ut : tests) {
			RuntimeConstant c = null;
			if (ut instanceof RuntimeComparisonUnaryTest cmp && cmp.operator() == RuntimeUnaryTestOperator.EQUAL
					&& cmp.endpoint() instanceof RuntimeConstant rc) {
				c = rc;
			} else if (ut instanceof RuntimeExpressionUnaryTest et && et.expression() instanceof RuntimeConstant rc) {
				c = rc;
			}
			if (c == null || (c.kind() != RuntimeConstantKind.STRING && c.kind() != RuntimeConstantKind.NUMBER
					&& c.kind() != RuntimeConstantKind.BOOLEAN)) {
				return null;
			}
			if (uniformKind == null) {
				uniformKind = c.kind();
			} else if (uniformKind != c.kind()) {
				return null;
			}
			literals.add(emitExpression(c));
		}
		return literals;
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
