package io.finmsg.dmn.generator.duckdb;

import io.finmsg.dmn.ir.*;
import io.finmsg.dmn.ir.sql.SqlRangeTreeOptimizer;
import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import java.util.*;

/**
 * Lowers DMN Runtime IR expressions and decision tables into native zero-UDF
 * DuckDB SQL expressions preserving FEEL three-valued null logic and bounded
 * {@code DECIMAL(p, s)} arithmetic ({@code IDEA-023}).
 */
final class DuckDbExpressionEmitter {

	private final Map<Integer, String> slotNames;
	private final Map<Integer, RuntimeBkm> bkmBySlot;
	private final Map<String, RuntimeBkm> bkmByName;
	private final Map<Integer, Map<String, RuntimeFunctionDefinition>> contextFunctionsBySlot;
	private final ExternalJavaPolicy externalJavaPolicy;
	private final String decimalType;
	private final Deque<List<String>> lexicalFrames = new ArrayDeque<>();
	private final Deque<Map<Integer, RuntimeFunctionDefinition>> localFunctionFrames = new ArrayDeque<>();
	private final Set<Integer> activeBkmSlots = new HashSet<>();

	DuckDbExpressionEmitter(Map<Integer, String> slotNames, Map<Integer, RuntimeBkm> bkmBySlot,
			Map<Integer, Map<String, RuntimeFunctionDefinition>> contextFunctionsBySlot,
			ExternalJavaPolicy externalJavaPolicy, String decimalType) {
		this.slotNames = slotNames;
		this.bkmBySlot = bkmBySlot;
		this.contextFunctionsBySlot = contextFunctionsBySlot;
		this.externalJavaPolicy = externalJavaPolicy;
		this.decimalType = decimalType;
		this.bkmByName = new LinkedHashMap<>();
		for (var e : bkmBySlot.entrySet()) {
			String name = slotNames.get(e.getKey());
			if (name != null) {
				this.bkmByName.put(name, e.getValue());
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
			String cond = emitExpression(iff.condition());
			String thenSql = emitExpression(iff.thenExpression());
			String elseSql = emitExpression(iff.elseExpression());
			RuntimeTypeKind tk = iff.thenExpression().type().kind();
			RuntimeTypeKind ek = iff.elseExpression().type().kind();
			if (tk == RuntimeTypeKind.NUMBER && (ek == RuntimeTypeKind.ANY || ek == RuntimeTypeKind.STRING)) {
				elseSql = "TRY_CAST((" + elseSql + ") AS " + decimalType + ")";
			} else if (ek == RuntimeTypeKind.NUMBER && (tk == RuntimeTypeKind.ANY || tk == RuntimeTypeKind.STRING)) {
				thenSql = "TRY_CAST((" + thenSql + ") AS " + decimalType + ")";
			} else if (thenSql.equals("CAST([] AS VARCHAR[])") && ek == RuntimeTypeKind.LIST) {
				String elType = DuckDbTypeMapper.toDuckDbType(iff.elseExpression().type(), decimalType);
				if (elType.endsWith("[]")) {
					thenSql = "CAST([] AS " + elType + ")";
				}
			} else if (elseSql.equals("CAST([] AS VARCHAR[])") && tk == RuntimeTypeKind.LIST) {
				String elType = DuckDbTypeMapper.toDuckDbType(iff.thenExpression().type(), decimalType);
				if (elType.endsWith("[]")) {
					elseSql = "CAST([] AS " + elType + ")";
				}
			}
			return "CASE WHEN (" + cond + ") IS TRUE THEN " + thenSql + " ELSE " + elseSql + " END";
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
			if (list.elements().isEmpty()) {
				String listSqlType = DuckDbTypeMapper.toDuckDbType(list.type(), decimalType);
				if (!listSqlType.endsWith("[]")) {
					listSqlType = "VARCHAR[]";
				}
				return "CAST([] AS " + listSqlType + ")";
			}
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
			return emitContext(ctx);
		}
		if (expr instanceof RuntimePathExpression path) {
			String src = emitExpression(path.source());
			String member = path.member().replace("'", "''");
			String extracted = "json_extract_string(" + src + ", '$." + member + "')";
			return switch (path.type().kind()) {
				case NUMBER -> "TRY_CAST(" + extracted + " AS " + decimalType + ")";
				case BOOLEAN -> "TRY_CAST(" + extracted + " AS BOOLEAN)";
				case DATE -> "TRY_CAST(" + extracted + " AS DATE)";
				case TIME -> "TRY_CAST(" + extracted + " AS TIME)";
				case DATE_TIME -> "TRY_CAST(" + extracted + " AS TIMESTAMP)";
				case CONTEXT, LIST -> "json_extract(" + src + ", '$." + member + "')";
				default -> extracted;
			};
		}
		if (expr instanceof RuntimeDescendantExpression desc) {
			String src = emitExpression(desc.source());
			return "json_extract(" + src + ", '$.." + desc.member().replace("'", "''") + "')";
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
		if (expr instanceof RuntimeInstanceOfExpression iof) {
			return emitInstanceOf(iof);
		}
		if (expr instanceof RuntimeRangeExpression range) {
			return "json_object('start', " + range.lower().map(this::emitExpression).orElse("NULL") + ", 'end', "
					+ range.upper().map(this::emitExpression).orElse("NULL") + ", 'startIncluded', "
					+ (range.lowerBoundary() == RuntimeRangeBoundary.CLOSED ? "TRUE" : "FALSE") + ", 'endIncluded', "
					+ (range.upperBoundary() == RuntimeRangeBoundary.CLOSED ? "TRUE" : "FALSE") + ")";
		}
		if (expr instanceof RuntimeFunctionDefinition) {
			return "NULL";
		}
		throw new UnsupportedOperationException(
				"Expression kind '" + expr.getClass().getSimpleName() + "' is not natively supported in DuckDB SQL.");
	}

	private String emitContext(RuntimeContextExpression ctx) {
		List<String> frame = new ArrayList<>();
		Map<Integer, RuntimeFunctionDefinition> fnFrame = new LinkedHashMap<>();
		lexicalFrames.push(frame);
		localFunctionFrames.push(fnFrame);
		try {
			StringJoiner sj = new StringJoiner(", ", "json_object(", ")");
			String finalResult = null;
			for (int i = 0; i < ctx.entries().size(); i++) {
				RuntimeContextEntry entry = ctx.entries().get(i);
				int slot = entry.localSlot() >= 0 ? entry.localSlot() : i;
				while (frame.size() <= slot) {
					frame.add("NULL");
				}
				if (entry.expression() instanceof RuntimeFunctionDefinition fnDef) {
					fnFrame.put(slot, fnDef);
					frame.set(slot, "NULL");
					continue;
				}
				String val = emitExpression(entry.expression());
				frame.set(slot, val);
				if (entry.name().isEmpty()) {
					finalResult = val;
				} else {
					sj.add(stringLiteral(entry.name())).add(val);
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
			return "CAST([] AS JSON[])";
		}
		StringJoiner rows = new StringJoiner(", ", "LIST_VALUE(", ")");
		for (List<RuntimeExpression> row : rel.rows()) {
			StringJoiner obj = new StringJoiner(", ", "json_object(", ")");
			for (int c = 0; c < rel.columns().size(); c++) {
				obj.add(stringLiteral(rel.columns().get(c).name())).add(emitExpression(row.get(c)));
			}
			rows.add(obj.toString());
		}
		return rows.toString();
	}

	private String emitFilter(RuntimeFilterExpression filter) {
		String src = emitExpression(filter.source());
		if (filter.filter().type().kind() == RuntimeTypeKind.NUMBER) {
			String idx = emitExpression(filter.filter());
			return "CASE WHEN CAST(" + idx + " AS INTEGER) > 0 THEN (" + src + ")[CAST(" + idx
					+ " AS INTEGER)] WHEN CAST(" + idx + " AS INTEGER) < 0 THEN (" + src + ")[LEN(" + src + ") + CAST("
					+ idx + " AS INTEGER) + 1] ELSE NULL END";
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
			return "LIST_FILTER(" + src + ", __item -> (" + pred + ") IS TRUE)";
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
		List<String> sources = new ArrayList<>();
		List<String> vars = new ArrayList<>();
		for (RuntimeIteration it : forExpr.iterations()) {
			String varName = "__el_" + it.localSlot();
			frame.set(it.localSlot(), varName);
			vars.add(varName);
			if (it.end().isPresent()) {
				String start = emitExpression(it.source());
				String end = emitExpression(it.end().get());
				sources.add("RANGE(CAST(" + start + " AS BIGINT), CAST(" + end + " AS BIGINT) + 1)");
			} else {
				sources.add(emitExpression(it.source()));
			}
		}
		lexicalFrames.push(frame);
		localFunctionFrames.push(Map.of());
		try {
			String body = emitExpression(forExpr.result());
			if (sources.size() == 1) {
				return "LIST_TRANSFORM(" + sources.get(0) + ", " + vars.get(0) + " -> " + body + ")";
			}
			String nested = body;
			for (int i = sources.size() - 1; i >= 0; i--) {
				nested = "LIST_TRANSFORM(" + sources.get(i) + ", " + vars.get(i) + " -> " + nested + ")";
				if (i < sources.size() - 1) {
					nested = "FLATTEN(" + nested + ")";
				}
			}
			return nested;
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
		List<String> sources = new ArrayList<>();
		List<String> vars = new ArrayList<>();
		for (RuntimeQuantifiedBinding b : quant.bindings()) {
			String varName = "__q_" + b.localSlot();
			frame.set(b.localSlot(), varName);
			vars.add(varName);
			sources.add(emitExpression(b.source()));
		}
		lexicalFrames.push(frame);
		localFunctionFrames.push(Map.of());
		try {
			String cond = emitExpression(quant.satisfies());
			String mapped = "LIST_TRANSFORM(" + sources.get(0) + ", " + vars.get(0) + " -> (" + cond + ") IS TRUE)";
			for (int i = 1; i < sources.size(); i++) {
				mapped = "FLATTEN(LIST_TRANSFORM(" + sources.get(i) + ", " + vars.get(i) + " -> " + mapped + "))";
			}
			return quant.quantifier() == RuntimeQuantifier.SOME
					? "COALESCE(LIST_BOOL_OR(" + mapped + "), FALSE)"
					: "COALESCE(LIST_BOOL_AND(" + mapped + "), TRUE)";
		} finally {
			localFunctionFrames.pop();
			lexicalFrames.pop();
		}
	}

	private String emitInstanceOf(RuntimeInstanceOfExpression iof) {
		String val = emitExpression(iof.expression());
		return switch (iof.testedType().kind()) {
			case NULL -> "((" + val + ") IS NULL)";
			case ANY -> "TRUE";
			default -> "((" + val + ") IS NOT NULL)";
		};
	}

	private String asDecimalIfAny(RuntimeExpression e, String sql) {
		if (e.type().kind() == RuntimeTypeKind.ANY || e.type().kind() == RuntimeTypeKind.STRING) {
			return "TRY_CAST((" + sql + ") AS " + decimalType + ")";
		}
		return sql;
	}

	private String emitUnary(RuntimeUnaryExpression u) {
		String op = emitExpression(u.operand());
		return switch (u.operator()) {
			case POSITIVE -> "(+" + asDecimalIfAny(u.operand(), op) + ")";
			case NEGATE -> "(-(" + asDecimalIfAny(u.operand(), op) + "))";
			case NOT -> "(NOT (" + op + "))";
		};
	}

	private String emitBinary(RuntimeBinaryExpression b) {
		String l = emitExpression(b.left());
		String r = emitExpression(b.right());
		RuntimeTypeKind lk = b.left().type().kind();
		RuntimeTypeKind rk = b.right().type().kind();
		return switch (b.operator()) {
			case ADD -> {
				if (lk == RuntimeTypeKind.STRING || rk == RuntimeTypeKind.STRING
						|| b.type().kind() == RuntimeTypeKind.STRING) {
					yield "((" + l + ") || (" + r + "))";
				}
				if (lk == RuntimeTypeKind.NUMBER || rk == RuntimeTypeKind.NUMBER
						|| b.type().kind() == RuntimeTypeKind.NUMBER) {
					yield "((" + asDecimalIfAny(b.left(), l) + ") + (" + asDecimalIfAny(b.right(), r) + "))";
				}
				yield "((" + l + ") + (" + r + "))";
			}
			case SUBTRACT -> "((" + asDecimalIfAny(b.left(), l) + ") - (" + asDecimalIfAny(b.right(), r) + "))";
			case MULTIPLY -> "((" + asDecimalIfAny(b.left(), l) + ") * (" + asDecimalIfAny(b.right(), r) + "))";
			case DIVIDE -> {
				String ld = asDecimalIfAny(b.left(), l);
				String rd = asDecimalIfAny(b.right(), r);
				yield "CASE WHEN (" + rd + ") = 0 THEN NULL ELSE CAST(CAST((" + ld + ") AS " + decimalType
						+ ") / CAST((" + rd + ") AS " + decimalType + ") AS " + decimalType + ") END";
			}
			case POWER -> "CAST(POW(CAST((" + asDecimalIfAny(b.left(), l) + ") AS DOUBLE), CAST(("
					+ asDecimalIfAny(b.right(), r) + ") AS DOUBLE)) AS " + decimalType + ")";
			case EQUAL -> {
				if (lk == RuntimeTypeKind.NUMBER && rk == RuntimeTypeKind.ANY) {
					r = asDecimalIfAny(b.right(), r);
				} else if (rk == RuntimeTypeKind.NUMBER && lk == RuntimeTypeKind.ANY) {
					l = asDecimalIfAny(b.left(), l);
				}
				yield "((" + l + ") IS NOT DISTINCT FROM (" + r + "))";
			}
			case NOT_EQUAL -> {
				if (lk == RuntimeTypeKind.NUMBER && rk == RuntimeTypeKind.ANY) {
					r = asDecimalIfAny(b.right(), r);
				} else if (rk == RuntimeTypeKind.NUMBER && lk == RuntimeTypeKind.ANY) {
					l = asDecimalIfAny(b.left(), l);
				}
				yield "((" + l + ") IS DISTINCT FROM (" + r + "))";
			}
			case LESS -> "((" + (rk == RuntimeTypeKind.NUMBER ? asDecimalIfAny(b.left(), l) : l) + ") < ("
					+ (lk == RuntimeTypeKind.NUMBER ? asDecimalIfAny(b.right(), r) : r) + "))";
			case LESS_EQUAL -> "((" + (rk == RuntimeTypeKind.NUMBER ? asDecimalIfAny(b.left(), l) : l) + ") <= ("
					+ (lk == RuntimeTypeKind.NUMBER ? asDecimalIfAny(b.right(), r) : r) + "))";
			case GREATER -> "((" + (rk == RuntimeTypeKind.NUMBER ? asDecimalIfAny(b.left(), l) : l) + ") > ("
					+ (lk == RuntimeTypeKind.NUMBER ? asDecimalIfAny(b.right(), r) : r) + "))";
			case GREATER_EQUAL -> "((" + (rk == RuntimeTypeKind.NUMBER ? asDecimalIfAny(b.left(), l) : l) + ") >= ("
					+ (lk == RuntimeTypeKind.NUMBER ? asDecimalIfAny(b.right(), r) : r) + "))";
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
			case "sqrt" -> "CAST(SQRT(CAST(" + args.get(0) + " AS DOUBLE)) AS " + decimalType + ")";
			case "exp" -> "CAST(EXP(CAST(" + args.get(0) + " AS DOUBLE)) AS " + decimalType + ")";
			case "log" -> "CAST(LN(CAST(" + args.get(0) + " AS DOUBLE)) AS " + decimalType + ")";
			case "modulo" -> "((" + args.get(0) + ") % (" + args.get(1) + "))";
			case "decimal", "round", "round half up", "round half even", "round up",
					"round down" ->
				args.size() >= 2
						? "ROUND(" + asDecimalIfAny(call.arguments().get(0), args.get(0)) + ", CAST("
								+ asDecimalIfAny(call.arguments().get(1), args.get(1)) + " AS INTEGER))"
						: "ROUND(" + asDecimalIfAny(call.arguments().get(0), args.get(0)) + ")";
			case "odd" -> "(ABS(CAST(" + args.get(0) + " AS BIGINT)) % 2 = 1)";
			case "even" -> "(ABS(CAST(" + args.get(0) + " AS BIGINT)) % 2 = 0)";
			case "min" -> args.size() == 1 ? "LIST_MIN(" + args.get(0) + ")" : "LEAST(" + String.join(", ", args) + ")";
			case "max" ->
				args.size() == 1 ? "LIST_MAX(" + args.get(0) + ")" : "GREATEST(" + String.join(", ", args) + ")";
			case "sum" -> "LIST_SUM(" + args.get(0) + ")";
			case "product" -> "LIST_PRODUCT(" + args.get(0) + ")";
			case "count" -> "CAST(LEN(" + args.get(0) + ") AS " + decimalType + ")";
			case "mean" -> "LIST_AVG(" + args.get(0) + ")";
			case "median" -> "LIST_MEDIAN(" + args.get(0) + ")";
			case "string" -> "CAST(" + args.get(0) + " AS VARCHAR)";
			case "number" -> "CAST(" + args.get(0) + " AS " + decimalType + ")";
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
			case "substring before" -> "CASE WHEN STRPOS(" + args.get(0) + ", " + args.get(1) + ") > 0 THEN SUBSTRING("
					+ args.get(0) + ", 1, STRPOS(" + args.get(0) + ", " + args.get(1) + ") - 1) ELSE '' END";
			case "substring after" -> "CASE WHEN STRPOS(" + args.get(0) + ", " + args.get(1) + ") > 0 THEN SUBSTRING("
					+ args.get(0) + ", STRPOS(" + args.get(0) + ", " + args.get(1) + ") + LENGTH(" + args.get(1)
					+ ")) ELSE '' END";
			case "replace" -> "REGEXP_REPLACE(" + args.get(0) + ", " + args.get(1) + ", " + args.get(2) + ", 'g')";
			case "matches" -> "REGEXP_MATCHES(" + args.get(0) + ", " + args.get(1) + ")";
			case "split" -> "STRING_SPLIT_REGEX(" + args.get(0) + ", " + args.get(1) + ")";
			case "string join" -> args.size() >= 2
					? "ARRAY_TO_STRING(" + args.get(0) + ", COALESCE(" + args.get(1) + ", ''))"
					: "ARRAY_TO_STRING(" + args.get(0) + ", '')";
			case "list contains" -> "LIST_CONTAINS(" + args.get(0) + ", " + args.get(1) + ")";
			case "sublist" -> args.size() >= 3
					? "LIST_SLICE(" + args.get(0) + ", CAST(" + args.get(1) + " AS INTEGER), CAST(" + args.get(1)
							+ " AS INTEGER) + CAST(" + args.get(2) + " AS INTEGER) - 1)"
					: "LIST_SLICE(" + args.get(0) + ", CAST(" + args.get(1) + " AS INTEGER), LEN(" + args.get(0) + "))";
			case "remove" -> "LIST_CONCAT(CASE WHEN CAST(" + args.get(1) + " AS INTEGER) <= 1 THEN [] ELSE LIST_SLICE("
					+ args.get(0) + ", 1, CAST(" + args.get(1) + " AS INTEGER) - 1) END, LIST_SLICE(" + args.get(0)
					+ ", CAST(" + args.get(1) + " AS INTEGER) + 1, LEN(" + args.get(0) + ")))";
			case "insert before" -> "LIST_CONCAT(LIST_CONCAT(CASE WHEN CAST(" + args.get(1)
					+ " AS INTEGER) <= 1 THEN [] ELSE LIST_SLICE(" + args.get(0) + ", 1, CAST(" + args.get(1)
					+ " AS INTEGER) - 1) END, LIST_VALUE(" + args.get(2) + ")), LIST_SLICE(" + args.get(0) + ", CAST("
					+ args.get(1) + " AS INTEGER), LEN(" + args.get(0) + ")))";
			case "index of" -> "LIST_FILTER(RANGE(1, LEN(" + args.get(0) + ") + 1), __idx -> (" + args.get(0)
					+ ")[__idx] IS NOT DISTINCT FROM (" + args.get(1) + "))";
			case "append" ->
				"LIST_CONCAT(" + args.get(0) + ", LIST_VALUE(" + String.join(", ", args.subList(1, args.size())) + "))";
			case "concatenate" -> "LIST_CONCAT(" + String.join(", ", args) + ")";
			case "union" -> "LIST_DISTINCT(LIST_CONCAT(" + String.join(", ", args) + "))";
			case "reverse" -> "LIST_REVERSE(" + args.get(0) + ")";
			case "distinct values" -> "LIST_DISTINCT(" + args.get(0) + ")";
			case "flatten" -> "FLATTEN(" + args.get(0) + ")";
			case "sort" -> "LIST_SORT(" + args.get(0) + ")";
			case "all" -> "COALESCE(LIST_BOOL_AND(" + args.get(0) + "), TRUE)";
			case "any" -> "COALESCE(LIST_BOOL_OR(" + args.get(0) + "), FALSE)";
			case "date" -> args.size() == 1
					? "CAST(" + args.get(0) + " AS DATE)"
					: "MAKE_DATE(CAST(" + args.get(0) + " AS INTEGER), CAST(" + args.get(1) + " AS INTEGER), CAST("
							+ args.get(2) + " AS INTEGER))";
			case "time" -> "CAST(" + args.get(0) + " AS TIME)";
			case "date and time" -> args.size() == 1
					? "CAST(" + args.get(0) + " AS TIMESTAMP)"
					: "CAST(CAST(" + args.get(0) + " AS VARCHAR) || ' ' || CAST(" + args.get(1)
							+ " AS VARCHAR) AS TIMESTAMP)";
			case "duration", "years and months duration" -> "CAST(" + args.get(0) + " AS VARCHAR)";
			case "now" -> "CURRENT_TIMESTAMP";
			case "today" -> "CURRENT_DATE";
			case "day of week" -> "STRFTIME(" + args.get(0) + ", '%A')";
			case "month of year" -> "STRFTIME(" + args.get(0) + ", '%B')";
			case "day of year" -> "CAST(DAYOFYEAR(" + args.get(0) + ") AS " + decimalType + ")";
			case "week of year" -> "CAST(WEEKOFYEAR(" + args.get(0) + ") AS " + decimalType + ")";
			case "get value" -> "json_extract_string(" + args.get(0) + ", '$.' || " + args.get(1) + ")";
			case "context" -> "json_object()";
			case "context put", "context merge" -> args.get(0);
			case "is defined" -> "((" + args.get(0) + ") IS NOT NULL)";
			case "range" -> "CAST(" + args.get(0) + " AS VARCHAR)";
			default -> throw new UnsupportedOperationException(
					"FEEL built-in '" + call.function() + "' is not yet mapped in DuckDB SQL.");
		};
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
			throw new UnsupportedOperationException("Recursive BKM invocation is not supported in DuckDB SQL.");
		}
		try {
			RuntimeFunctionDefinition fn = bkm.function()
					.orElseThrow(() -> new UnsupportedOperationException("BKM has no function body."));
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
				.orElseThrow(() -> new UnsupportedOperationException("Function body is empty."));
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

	private String emitExternalJavaBkm(RuntimeBkm bkm, RuntimeInvocationExpression inv) {
		if (bkm.function().isPresent()) {
			return emitExternalJavaFunction(bkm.function().get(), inv);
		}
		throw new UnsupportedOperationException("External Java BKM is not supported in DuckDB SQL.");
	}

	private String emitExternalJavaFunction(RuntimeFunctionDefinition fn, RuntimeInvocationExpression inv) {
		if (externalJavaPolicy == ExternalJavaPolicy.denyAll()) {
			throw new UnsupportedOperationException("External Java functions are disabled in DuckDB SQL.");
		}
		String methodName = extractExternalMethodName(fn.body().orElse(null));
		List<String> args = bindParameters(fn.parameters(), inv, new LinkedHashMap<>());
		if (methodName != null) {
			return switch (methodName) {
				case "cos" -> "CAST(COS(CAST(" + args.get(0) + " AS DOUBLE)) AS " + decimalType + ")";
				case "sin" -> "CAST(SIN(CAST(" + args.get(0) + " AS DOUBLE)) AS " + decimalType + ")";
				case "tan" -> "CAST(TAN(CAST(" + args.get(0) + " AS DOUBLE)) AS " + decimalType + ")";
				case "abs" -> "ABS(" + args.get(0) + ")";
				case "max" -> "GREATEST(" + String.join(", ", args) + ")";
				case "min" -> "LEAST(" + String.join(", ", args) + ")";
				case "sqrt" -> "CAST(SQRT(CAST(" + args.get(0) + " AS DOUBLE)) AS " + decimalType + ")";
				case "pow" -> "CAST(POW(CAST(" + args.get(0) + " AS DOUBLE), CAST(" + args.get(1) + " AS DOUBLE)) AS "
						+ decimalType + ")";
				case "exp" -> "CAST(EXP(CAST(" + args.get(0) + " AS DOUBLE)) AS " + decimalType + ")";
				case "log" -> "CAST(LN(CAST(" + args.get(0) + " AS DOUBLE)) AS " + decimalType + ")";
				case "floor" -> "FLOOR(" + args.get(0) + ")";
				case "ceil" -> "CEIL(" + args.get(0) + ")";
				default -> throw new UnsupportedOperationException(
						"External Java method '" + methodName + "' is not natively supported in DuckDB SQL.");
			};
		}
		throw new UnsupportedOperationException("External Java function is not natively supported in DuckDB SQL.");
	}

	private static String extractExternalMethodName(RuntimeExpression body) {
		if (body instanceof RuntimeContextExpression ctx) {
			for (RuntimeContextEntry entry : ctx.entries()) {
				if ("java".equals(entry.name()) && entry.expression() instanceof RuntimeContextExpression javaCtx) {
					for (RuntimeContextEntry je : javaCtx.entries()) {
						if ("method signature".equals(je.name()) && je.expression() instanceof RuntimeConstant c) {
							String sig = stripQuotes(c.value());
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
		throw new UnsupportedOperationException("Dynamic invocation is not natively supported in DuckDB SQL.");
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
			bound.add("NULL");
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
				bound.set(slot, nullLiteral(p.type()));
			} else if (argExpr instanceof RuntimeFunctionDefinition fnArg) {
				fnParamFrame.put(slot, fnArg);
				bound.set(slot, "NULL");
			} else if (argExpr instanceof RuntimeValueReference ref && bkmBySlot.containsKey(ref.sourceSlot())
					&& bkmBySlot.get(ref.sourceSlot()).function().isPresent()) {
				fnParamFrame.put(slot, bkmBySlot.get(ref.sourceSlot()).function().get());
				bound.set(slot, "NULL");
			} else {
				bound.set(slot, "(" + emitExpression(argExpr) + ")");
			}
		}
		return bound;
	}

	private String emitDecisionTable(RuntimeDecisionTable table, RuntimeType resultType) {
		List<String> inputExprs = new ArrayList<>();
		for (RuntimeDecisionTableInput in : table.inputs()) {
			inputExprs.add(emitExpression(in.expression()));
		}

		if (table.hitPolicy() == RuntimeHitPolicy.COLLECT || table.hitPolicy() == RuntimeHitPolicy.RULE_ORDER
				|| table.hitPolicy() == RuntimeHitPolicy.OUTPUT_ORDER) {
			return emitCollectTable(table, inputExprs, resultType);
		}

		String defaultSql = table.outputs().size() == 1
				? table.outputs().get(0).defaultValue().map(this::emitExpression)
						.orElseGet(() -> nullLiteral(resultType))
				: "NULL";

		if (table.rules().isEmpty()) {
			return defaultSql;
		}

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
