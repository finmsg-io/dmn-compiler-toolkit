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
	private final Map<Integer, RuntimeDecision> decisionsBySlot;
	private final Map<Integer, Map<String, RuntimeFunctionDefinition>> contextFunctionsBySlot;
	private final ExternalJavaPolicy externalJavaPolicy;
	private final String decimalType;
	private final Deque<List<String>> lexicalFrames = new ArrayDeque<>();
	private final Deque<List<RuntimeTypeKind>> lexicalTypeFrames = new ArrayDeque<>();
	private final Deque<Map<Integer, RuntimeFunctionDefinition>> localFunctionFrames = new ArrayDeque<>();
	private final Set<Integer> activeBkmSlots = new HashSet<>();

	DuckDbExpressionEmitter(Map<Integer, String> slotNames, Map<Integer, RuntimeBkm> bkmBySlot,
			Map<Integer, RuntimeDecision> decisionsBySlot,
			Map<Integer, Map<String, RuntimeFunctionDefinition>> contextFunctionsBySlot,
			ExternalJavaPolicy externalJavaPolicy, String decimalType) {
		this.slotNames = slotNames;
		this.bkmBySlot = bkmBySlot;
		this.decisionsBySlot = decisionsBySlot;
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
			RuntimeExpression expr = decision.expression().get();
			String sql = emitExpression(expr);
			if (expr.type().kind() == RuntimeTypeKind.LIST && decision.type().kind() != RuntimeTypeKind.LIST
					&& decision.type().kind() != RuntimeTypeKind.ANY) {
				return "CASE WHEN LEN(" + sql + ") = 1 THEN (" + sql + ")[1] ELSE NULL END";
			}
			return sql;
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
			RuntimeTypeKind tk = effectiveKind(iff.thenExpression());
			RuntimeTypeKind ek = effectiveKind(iff.elseExpression());
			if (tk == RuntimeTypeKind.NUMBER && ek == RuntimeTypeKind.ANY) {
				elseSql = "TRY_CAST((" + elseSql + ") AS " + decimalType + ")";
			} else if (ek == RuntimeTypeKind.NUMBER && tk == RuntimeTypeKind.ANY) {
				thenSql = "TRY_CAST((" + thenSql + ") AS " + decimalType + ")";
			} else if ((tk == RuntimeTypeKind.NUMBER && ek == RuntimeTypeKind.STRING)
					|| (ek == RuntimeTypeKind.NUMBER && tk == RuntimeTypeKind.STRING)) {
				if (tk == RuntimeTypeKind.NUMBER) {
					thenSql = formatDecimalAsFeelString(thenSql);
				} else {
					elseSql = formatDecimalAsFeelString(elseSql);
				}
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
			return emitUnaryTests(emitExpression(inExpr.value()), effectiveKind(inExpr.value()), inExpr.tests());
		}
		if (expr instanceof RuntimeListExpression list) {
			if (list.elements().isEmpty()) {
				String listSqlType = DuckDbTypeMapper.toDuckDbType(list.type(), decimalType);
				if (!listSqlType.endsWith("[]")) {
					listSqlType = "VARCHAR[]";
				}
				return "CAST([] AS " + listSqlType + ")";
			}
			if (isHeterogeneousExprList(list.elements())) {
				StringJoiner sj = new StringJoiner(", ", "json_array(", ")");
				for (RuntimeExpression el : list.elements()) {
					sj.add(emitExpression(el));
				}
				return sj.toString();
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
			RuntimeTypeKind srcKind = effectiveKind(path.source());
			if (isTemporalKind(srcKind) || isDurationKind(srcKind)) {
				String temporalProp = tryEmitTemporalProperty(path.source(), src, srcKind, path.member());
				if (temporalProp != null) {
					return temporalProp;
				}
			}
			RuntimeTypeKind memberKind = effectiveKind(path);
			if (path.source().type().kind() == RuntimeTypeKind.LIST) {
				RuntimeType elType = path.type().kind() == RuntimeTypeKind.LIST && path.type().elementType() != null
						? path.type().elementType()
						: RuntimeType.scalar(RuntimeTypeKind.ANY);
				String itemExtract = emitJsonMemberExtract("__p", member, elType.kind());
				return "LIST_TRANSFORM(" + src + ", __p -> " + itemExtract + ")";
			}
			return emitJsonMemberExtract(src, member, memberKind);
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

	private boolean isHeterogeneousExprList(List<RuntimeExpression> elements) {
		RuntimeTypeKind firstKind = null;
		for (RuntimeExpression el : elements) {
			RuntimeTypeKind k = effectiveKind(el);
			if (k == RuntimeTypeKind.NULL) {
				continue;
			}
			if (firstKind == null) {
				firstKind = k;
			} else if (firstKind != k && (firstKind == RuntimeTypeKind.LIST || k == RuntimeTypeKind.LIST
					|| firstKind == RuntimeTypeKind.CONTEXT || k == RuntimeTypeKind.CONTEXT
					|| (firstKind == RuntimeTypeKind.STRING && k == RuntimeTypeKind.NUMBER)
					|| (firstKind == RuntimeTypeKind.NUMBER && k == RuntimeTypeKind.STRING)
					|| (firstKind == RuntimeTypeKind.ANY && k == RuntimeTypeKind.NUMBER)
					|| (firstKind == RuntimeTypeKind.NUMBER && k == RuntimeTypeKind.ANY))) {
				return true;
			}
		}
		return false;
	}

	private String emitJsonMemberExtract(String src, String member, RuntimeTypeKind targetKind) {
		String escaped = member.replace("\\", "\\\\").replace("\"", "\\\"").replace("'", "''");
		String path = "$." + (member.matches("[A-Za-z_][A-Za-z0-9_]*") ? escaped : "\"" + escaped + "\"");
		String extracted = "json_extract_string(" + src + ", '" + path + "')";
		return switch (targetKind) {
			case NUMBER -> "TRY_CAST(" + extracted + " AS " + decimalType + ")";
			case BOOLEAN -> "TRY_CAST(" + extracted + " AS BOOLEAN)";
			case DATE -> "TRY_CAST(" + extracted + " AS DATE)";
			case TIME -> "TRY_CAST(" + extracted + " AS TIME)";
			case DATE_TIME -> "TRY_CAST(" + extracted + " AS TIMESTAMPTZ)";
			case CONTEXT, LIST -> "json_extract(" + src + ", '" + path + "')";
			default -> extracted;
		};
	}

	private String emitContext(RuntimeContextExpression ctx) {
		boolean pushedRoot = lexicalFrames.isEmpty();
		List<String> frame = pushedRoot ? new ArrayList<>() : lexicalFrames.peek();
		List<RuntimeTypeKind> typeFrame = pushedRoot ? new ArrayList<>() : lexicalTypeFrames.peek();
		Map<Integer, RuntimeFunctionDefinition> fnFrame = pushedRoot
				? new LinkedHashMap<>()
				: localFunctionFrames.peek();
		if (pushedRoot) {
			lexicalFrames.push(frame);
			lexicalTypeFrames.push(typeFrame);
			localFunctionFrames.push(fnFrame);
		}
		try {
			StringJoiner sj = new StringJoiner(", ", "json_object(", ")");
			String finalResult = null;
			for (int i = 0; i < ctx.entries().size(); i++) {
				RuntimeContextEntry entry = ctx.entries().get(i);
				String val;
				if (entry.expression() instanceof RuntimeFunctionDefinition fnDef) {
					if (entry.localSlot() >= 0) {
						while (frame.size() <= entry.localSlot()) {
							frame.add("NULL");
							typeFrame.add(RuntimeTypeKind.ANY);
						}
						fnFrame.put(entry.localSlot(), fnDef);
						frame.set(entry.localSlot(), "NULL");
						typeFrame.set(entry.localSlot(), RuntimeTypeKind.ANY);
					}
					continue;
				}
				val = emitExpression(entry.expression());
				if (entry.name().isEmpty() && entry.localSlot() == -1) {
					finalResult = val;
					break;
				}
				if (entry.localSlot() >= 0) {
					while (frame.size() <= entry.localSlot()) {
						frame.add("NULL");
						typeFrame.add(RuntimeTypeKind.ANY);
					}
					frame.set(entry.localSlot(), val);
					typeFrame.set(entry.localSlot(), effectiveKind(entry.expression()));
				}
				if (entry.name().isEmpty()) {
					finalResult = val;
				} else {
					sj.add(stringLiteral(entry.name())).add(val);
				}
			}
			return finalResult != null ? finalResult : sj.toString();
		} finally {
			if (pushedRoot) {
				localFunctionFrames.pop();
				lexicalTypeFrames.pop();
				lexicalFrames.pop();
			}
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
		List<RuntimeTypeKind> typeFrame = new ArrayList<>();
		int slot = Math.max(0, filter.localSlot());
		RuntimeTypeKind elemKind = filter.source().type().elementType() != null
				? filter.source().type().elementType().kind()
				: RuntimeTypeKind.ANY;
		while (frame.size() <= slot) {
			frame.add("__item");
			typeFrame.add(elemKind);
		}
		lexicalFrames.push(frame);
		lexicalTypeFrames.push(typeFrame);
		localFunctionFrames.push(Map.of());
		try {
			String pred = emitExpression(filter.filter());
			return "LIST_FILTER(" + src + ", __item -> (" + pred + ") IS TRUE)";
		} finally {
			localFunctionFrames.pop();
			lexicalTypeFrames.pop();
			lexicalFrames.pop();
		}
	}

	private String emitFor(RuntimeForExpression forExpr) {
		List<String> frame = new ArrayList<>();
		List<RuntimeTypeKind> typeFrame = new ArrayList<>();
		int maxSlot = Math.max(0, forExpr.partialSlot());
		for (RuntimeIteration it : forExpr.iterations()) {
			maxSlot = Math.max(maxSlot, it.localSlot());
		}
		while (frame.size() <= maxSlot) {
			frame.add("__el_" + frame.size());
			typeFrame.add(RuntimeTypeKind.ANY);
		}
		List<String> sources = new ArrayList<>();
		List<String> vars = new ArrayList<>();
		for (RuntimeIteration it : forExpr.iterations()) {
			String varName = "__el_" + it.localSlot();
			frame.set(it.localSlot(), varName);
			typeFrame.set(it.localSlot(),
					it.end().isPresent()
							? RuntimeTypeKind.NUMBER
							: (it.source().type().elementType() != null
									? it.source().type().elementType().kind()
									: RuntimeTypeKind.ANY));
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
		lexicalTypeFrames.push(typeFrame);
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
			lexicalTypeFrames.pop();
			lexicalFrames.pop();
		}
	}

	private String emitQuantified(RuntimeQuantifiedExpression quant) {
		List<String> frame = new ArrayList<>();
		List<RuntimeTypeKind> typeFrame = new ArrayList<>();
		int maxSlot = 0;
		for (RuntimeQuantifiedBinding b : quant.bindings()) {
			maxSlot = Math.max(maxSlot, b.localSlot());
		}
		while (frame.size() <= maxSlot) {
			frame.add("__q_" + frame.size());
			typeFrame.add(RuntimeTypeKind.ANY);
		}
		List<String> sources = new ArrayList<>();
		List<String> vars = new ArrayList<>();
		for (RuntimeQuantifiedBinding b : quant.bindings()) {
			String varName = "__q_" + b.localSlot();
			frame.set(b.localSlot(), varName);
			typeFrame.set(b.localSlot(),
					b.source().type().elementType() != null
							? b.source().type().elementType().kind()
							: RuntimeTypeKind.ANY);
			vars.add(varName);
			sources.add(emitExpression(b.source()));
		}
		lexicalFrames.push(frame);
		lexicalTypeFrames.push(typeFrame);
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
			lexicalTypeFrames.pop();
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

	private static boolean isTemporalKind(RuntimeTypeKind k) {
		return k == RuntimeTypeKind.DATE || k == RuntimeTypeKind.TIME || k == RuntimeTypeKind.DATE_TIME;
	}

	private static boolean isDurationKind(RuntimeTypeKind k) {
		return k == RuntimeTypeKind.DURATION || k == RuntimeTypeKind.DAYS_TIME_DURATION
				|| k == RuntimeTypeKind.YEARS_MONTHS_DURATION;
	}

	private List<RuntimeExpression> resolveDateAndTimeArgs(int slot) {
		RuntimeDecision dec = decisionsBySlot.get(slot);
		if (dec != null && dec.expression().isPresent()) {
			RuntimeExpression de = dec.expression().get();
			if (de instanceof RuntimeFunctionCall fc && "date and time".equalsIgnoreCase(fc.function().trim())) {
				return fc.arguments();
			}
			if (de instanceof RuntimeInvocationExpression inv && inv.function().isPresent()
					&& "date and time".equalsIgnoreCase(inv.function().get().trim())) {
				return !inv.positionalArguments().isEmpty()
						? inv.positionalArguments()
						: inv.namedArguments().stream().map(RuntimeNamedArgument::expression).toList();
			}
		}
		return null;
	}

	private String tryEmitTemporalProperty(RuntimeExpression source, String src, RuntimeTypeKind srcKind,
			String member) {
		// FEEL date and time(d, t) preserves exact wall-clock date/time components and
		// time offset of (d, t) regardless of session timezone.
		if (source instanceof RuntimeValueReference ref) {
			List<RuntimeExpression> dtArgs = resolveDateAndTimeArgs(ref.sourceSlot());
			if (dtArgs != null && dtArgs.size() >= 2) {
				if ("year".equals(member) || "month".equals(member) || "day".equals(member)
						|| "weekday".equals(member)) {
					src = emitExpression(dtArgs.get(0));
				} else if ("hour".equals(member) || "minute".equals(member) || "second".equals(member)) {
					src = "CAST(REGEXP_REPLACE(CAST(" + emitExpression(dtArgs.get(1))
							+ " AS VARCHAR), '(Z|[+-]\\d\\d(:\\d\\d)?)$', '') AS TIME)";
				} else if ("time offset".equals(member)) {
					return "TO_SECONDS(CAST(EXTRACT(TIMEZONE FROM " + emitExpression(dtArgs.get(1)) + ") AS INTEGER))";
				}
			}
		}
		if ("time offset".equals(member)) {
			return "TO_SECONDS(CAST(EXTRACT(TIMEZONE FROM " + src + ") AS INTEGER))";
		}
		String target = isDurationKind(srcKind) ? toDuckDbInterval(src) : src;
		return switch (member) {
			case "year", "years" -> "CAST(EXTRACT(YEAR FROM " + target + ") AS " + decimalType + ")";
			case "month", "months" -> "CAST(EXTRACT(MONTH FROM " + target + ") AS " + decimalType + ")";
			case "day", "days" -> "CAST(EXTRACT(DAY FROM " + target + ") AS " + decimalType + ")";
			case "hour", "hours" -> "CAST(EXTRACT(HOUR FROM " + target + ") AS " + decimalType + ")";
			case "minute", "minutes" -> "CAST(EXTRACT(MINUTE FROM " + target + ") AS " + decimalType + ")";
			case "second", "seconds" -> "CAST(EXTRACT(SECOND FROM " + target + ") AS " + decimalType + ")";
			case "weekday" -> "CAST(ISODOW(" + target + ") AS " + decimalType + ")";
			default -> null;
		};
	}

	private static boolean isDurationOrStringKind(RuntimeTypeKind k) {
		return k == RuntimeTypeKind.DURATION || k == RuntimeTypeKind.DAYS_TIME_DURATION
				|| k == RuntimeTypeKind.YEARS_MONTHS_DURATION || k == RuntimeTypeKind.STRING
				|| k == RuntimeTypeKind.ANY;
	}

	private static String toDuckDbInterval(String sqlExpr) {
		String trimmed = sqlExpr.trim();
		if (trimmed.startsWith("'") && trimmed.endsWith("'") && trimmed.length() >= 3) {
			String iso = trimmed.substring(1, trimmed.length() - 1);
			try {
				java.time.Period p = java.time.Period.parse(iso);
				return "INTERVAL '" + p.getYears() + " years " + p.getMonths() + " months " + p.getDays() + " days'";
			} catch (Exception ignored) {
			}
			try {
				java.time.Duration d = java.time.Duration.parse(iso);
				return "INTERVAL '" + d.getSeconds() + " seconds'";
			} catch (Exception ignored) {
			}
		}
		return "TRY_CAST(REGEXP_REPLACE(REGEXP_REPLACE(REGEXP_REPLACE(REGEXP_REPLACE(REGEXP_REPLACE(REGEXP_REPLACE(REGEXP_REPLACE(CAST("
				+ sqlExpr
				+ " AS VARCHAR), '^(-?)P', '\\1'), 'T', ' '), '(\\d+)Y', '\\1 years '), '(\\d+)M', '\\1 months '), '(\\d+)D', '\\1 days '), '(\\d+)H', '\\1 hours '), '(\\d+)S', '\\1 seconds ') AS INTERVAL)";
	}

	private RuntimeTypeKind effectiveKind(RuntimeExpression e) {
		RuntimeTypeKind k = e.type().kind();
		if (k != RuntimeTypeKind.ANY) {
			return k;
		}
		if (e instanceof RuntimeLocalReference local) {
			return resolveLocalType(local.lexicalDepth(), local.localSlot());
		}
		if (e instanceof RuntimePathExpression path && path.source() instanceof RuntimeContextExpression ctx) {
			for (RuntimeContextEntry entry : ctx.entries()) {
				if (path.member().equals(entry.name())) {
					return effectiveKind(entry.expression());
				}
			}
		}
		if (e instanceof RuntimeConditionalExpression ce) {
			RuntimeTypeKind tk = effectiveKind(ce.thenExpression());
			RuntimeTypeKind ek = effectiveKind(ce.elseExpression());
			if (tk == ek && tk != RuntimeTypeKind.ANY) {
				return tk;
			}
			if (tk == RuntimeTypeKind.NULL && ek != RuntimeTypeKind.ANY) {
				return ek;
			}
			if (ek == RuntimeTypeKind.NULL && tk != RuntimeTypeKind.ANY) {
				return tk;
			}
		}
		if (e instanceof RuntimeBinaryExpression b) {
			if (b.operator() == RuntimeBinaryOperator.ADD) {
				RuntimeTypeKind lk = effectiveKind(b.left());
				RuntimeTypeKind rk = effectiveKind(b.right());
				if (lk == RuntimeTypeKind.STRING || rk == RuntimeTypeKind.STRING) {
					return RuntimeTypeKind.STRING;
				}
				if (lk == RuntimeTypeKind.NUMBER || rk == RuntimeTypeKind.NUMBER) {
					return RuntimeTypeKind.NUMBER;
				}
			} else if (b.operator() == RuntimeBinaryOperator.MULTIPLY || b.operator() == RuntimeBinaryOperator.DIVIDE
					|| b.operator() == RuntimeBinaryOperator.POWER) {
				return RuntimeTypeKind.NUMBER;
			} else if (b.operator() == RuntimeBinaryOperator.SUBTRACT) {
				RuntimeTypeKind lk = effectiveKind(b.left());
				if (!isTemporalKind(lk)) {
					return RuntimeTypeKind.NUMBER;
				}
			}
		}
		return k;
	}

	private RuntimeTypeKind resolveLocalType(int depth, int slot) {
		int idx = 0;
		for (List<RuntimeTypeKind> frame : lexicalTypeFrames) {
			if (idx == depth) {
				if (slot >= 0 && slot < frame.size()) {
					return frame.get(slot);
				}
				break;
			}
			idx++;
		}
		return RuntimeTypeKind.ANY;
	}

	private String asDecimalIfAny(RuntimeExpression e, String sql) {
		RuntimeTypeKind k = effectiveKind(e);
		if (k == RuntimeTypeKind.ANY || k == RuntimeTypeKind.STRING) {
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
		RuntimeTypeKind lk = effectiveKind(b.left());
		RuntimeTypeKind rk = effectiveKind(b.right());
		return switch (b.operator()) {
			case ADD -> {
				if (isTemporalKind(lk) && isDurationOrStringKind(rk)) {
					yield "((" + l + ") + (" + toDuckDbInterval(r) + "))";
				}
				if (isDurationOrStringKind(lk) && isTemporalKind(rk)) {
					yield "((" + toDuckDbInterval(l) + ") + (" + r + "))";
				}
				if (lk == RuntimeTypeKind.STRING || rk == RuntimeTypeKind.STRING
						|| b.type().kind() == RuntimeTypeKind.STRING) {
					yield "((" + l + ") || (" + r + "))";
				}
				if (lk == RuntimeTypeKind.NUMBER || rk == RuntimeTypeKind.NUMBER
						|| b.type().kind() == RuntimeTypeKind.NUMBER) {
					yield "((" + asDecimalIfAny(b.left(), l) + ") + (" + asDecimalIfAny(b.right(), r) + "))";
				}
				if (lk == RuntimeTypeKind.ANY && rk == RuntimeTypeKind.ANY) {
					String lu = l.trim();
					String ru = r.trim();
					if (lu.startsWith("'") || lu.startsWith("('") || lu.startsWith("json_extract_string(")
							|| lu.startsWith("(json_extract_string(") || ru.startsWith("'") || ru.startsWith("('")
							|| ru.startsWith("json_extract_string(") || ru.startsWith("(json_extract_string(")) {
						yield "((" + l + ") || (" + r + "))";
					}
					yield "((" + asDecimalIfAny(b.left(), l) + ") + (" + asDecimalIfAny(b.right(), r) + "))";
				}
				yield "((" + l + ") + (" + r + "))";
			}
			case SUBTRACT -> {
				if (isTemporalKind(lk) && isDurationOrStringKind(rk)) {
					yield "((" + l + ") - (" + toDuckDbInterval(r) + "))";
				}
				yield "((" + asDecimalIfAny(b.left(), l) + ") - (" + asDecimalIfAny(b.right(), r) + "))";
			}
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
			case "sum" -> (args.size() > 1 || call.arguments().get(0).type().kind() != RuntimeTypeKind.LIST)
					? "LIST_SUM(LIST_VALUE(" + String.join(", ", args) + "))"
					: "LIST_SUM(LIST_TRANSFORM(" + args.get(0) + ", __n -> TRY_CAST(__n AS " + decimalType + ")))";
			case "product" -> (args.size() > 1 || call.arguments().get(0).type().kind() != RuntimeTypeKind.LIST)
					? "LIST_PRODUCT(LIST_VALUE(" + String.join(", ", args) + "))"
					: "LIST_PRODUCT(LIST_TRANSFORM(" + args.get(0) + ", __n -> TRY_CAST(__n AS " + decimalType + ")))";
			case "count" -> "CAST(LEN(" + args.get(0) + ") AS " + decimalType + ")";
			case "mean" -> (args.size() > 1 || call.arguments().get(0).type().kind() != RuntimeTypeKind.LIST)
					? "LIST_AVG(LIST_VALUE(" + String.join(", ", args) + "))"
					: "LIST_AVG(LIST_TRANSFORM(" + args.get(0) + ", __n -> TRY_CAST(__n AS " + decimalType + ")))";
			case "median" -> (args.size() > 1 || call.arguments().get(0).type().kind() != RuntimeTypeKind.LIST)
					? "LIST_MEDIAN(LIST_VALUE(" + String.join(", ", args) + "))"
					: "LIST_MEDIAN(LIST_TRANSFORM(" + args.get(0) + ", __n -> TRY_CAST(__n AS " + decimalType + ")))";
			case "string" -> call.arguments().get(0).type().kind() == RuntimeTypeKind.NUMBER
					? "REGEXP_REPLACE(REGEXP_REPLACE(CAST(" + args.get(0)
							+ " AS VARCHAR), '(\\.\\d*?[1-9])0+$', '\\1'), '\\.0+$', '')"
					: "CAST(" + args.get(0) + " AS VARCHAR)";
			case "number" -> "CAST(" + args.get(0) + " AS " + decimalType + ")";
			case "string length" -> "CAST(LENGTH(" + args.get(0) + ") AS " + decimalType + ")";
			case "upper case" -> call.arguments().get(0).type().kind() == RuntimeTypeKind.LIST
					? "UPPER(CASE WHEN LEN(" + args.get(0) + ") = 1 THEN (" + args.get(0) + ")[1] ELSE NULL END)"
					: "UPPER(" + args.get(0) + ")";
			case "lower case" -> call.arguments().get(0).type().kind() == RuntimeTypeKind.LIST
					? "LOWER(CASE WHEN LEN(" + args.get(0) + ") = 1 THEN (" + args.get(0) + ")[1] ELSE NULL END)"
					: "LOWER(" + args.get(0) + ")";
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
			case "list contains" -> {
				RuntimeExpression listArg = call.arguments().get(0);
				RuntimeExpression elemArg = call.arguments().get(1);
				if (effectiveKind(elemArg) == RuntimeTypeKind.LIST && (listArg.type().elementType() == null
						|| listArg.type().elementType().kind() != RuntimeTypeKind.LIST)) {
					yield "LIST_CONTAINS(LIST_TRANSFORM(" + args.get(0) + ", __lc -> CAST(__lc AS VARCHAR)), CAST("
							+ args.get(1) + " AS VARCHAR))";
				}
				yield "LIST_CONTAINS(" + args.get(0) + ", " + args.get(1) + ")";
			}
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
			case "concatenate" -> {
				boolean mixedDepth = false;
				Boolean firstNested = null;
				for (RuntimeExpression a : call.arguments()) {
					boolean nested = (a.type().elementType() != null
							&& a.type().elementType().kind() == RuntimeTypeKind.LIST)
							|| (a instanceof RuntimeListExpression rl
									&& rl.elements().stream().anyMatch(this::isListProducing));
					if (firstNested == null) {
						firstNested = nested;
					} else if (firstNested != nested) {
						mixedDepth = true;
						break;
					}
				}
				if (mixedDepth) {
					List<String> norm = args.stream().map(a -> "LIST_TRANSFORM(" + a + ", __c -> CAST(__c AS VARCHAR))")
							.toList();
					yield "LIST_CONCAT(" + String.join(", ", norm) + ")";
				}
				yield "LIST_CONCAT(" + String.join(", ", args) + ")";
			}
			case "union" ->
				"(SELECT LIST_TRANSFORM(LIST_FILTER(RANGE(1, LEN(__u) + 1), __i -> LIST_POSITION(__u, __u[__i]) = __i), __i -> __u[__i]) FROM (SELECT LIST_CONCAT("
						+ String.join(", ", args) + ") AS __u))";
			case "reverse" -> "LIST_REVERSE(" + args.get(0) + ")";
			case "distinct values" ->
				"(SELECT LIST_TRANSFORM(LIST_FILTER(RANGE(1, LEN(__dv) + 1), __i -> CASE WHEN __dv[__i] IS NULL THEN LEN(LIST_FILTER(RANGE(1, __i), __j -> __dv[__j] IS NULL)) = 0 ELSE LIST_POSITION(__dv, __dv[__i]) = __i END), __i -> __dv[__i]) FROM (SELECT "
						+ args.get(0) + " AS __dv))";
			case "flatten" -> emitFlatten(call.arguments().get(0), args.get(0));
			case "sort" -> {
				RuntimeFunctionDefinition cmpFn = null;
				if (args.size() >= 2) {
					if (call.arguments().get(1) instanceof RuntimeFunctionDefinition inlineCmp) {
						cmpFn = inlineCmp;
					} else if (call.arguments().get(1) instanceof RuntimeLocalReference localRef) {
						cmpFn = resolveLocalFunction(localRef.lexicalDepth(), localRef.localSlot());
					}
				}
				if (cmpFn != null && cmpFn.body().isPresent()) {
					RuntimeExpression cmpBody = cmpFn.body().get();
					if (cmpBody instanceof RuntimeBinaryExpression cmpBin
							&& (cmpBin.operator() == RuntimeBinaryOperator.GREATER
									|| cmpBin.operator() == RuntimeBinaryOperator.GREATER_EQUAL)) {
						yield "LIST_REVERSE_SORT(" + args.get(0) + ")";
					}
					if (cmpBody instanceof RuntimeConditionalExpression cmpIf
							&& cmpIf.condition() instanceof RuntimeBinaryExpression eqBin
							&& eqBin.operator() == RuntimeBinaryOperator.EQUAL
							&& cmpIf.thenExpression() instanceof RuntimeConstant tc
							&& "true".equalsIgnoreCase(tc.value())) {
						RuntimeExpression pivot = eqBin.left() instanceof RuntimeLocalReference
								? eqBin.right()
								: eqBin.left();
						String pivotSql = emitExpression(pivot);
						yield "LIST_CONCAT(LIST_FILTER(" + args.get(0) + ", __s -> (__s) IS NOT DISTINCT FROM ("
								+ pivotSql + ")), LIST_FILTER(" + args.get(0) + ", __s -> (__s) IS DISTINCT FROM ("
								+ pivotSql + ")))";
					}
				}
				yield "LIST_SORT(" + args.get(0) + ")";
			}
			case "all" -> "COALESCE(LIST_BOOL_AND(" + args.get(0) + "), TRUE)";
			case "any" -> "COALESCE(LIST_BOOL_OR(" + args.get(0) + "), FALSE)";
			case "date" -> args.size() == 1
					? "CAST(" + args.get(0) + " AS DATE)"
					: "MAKE_DATE(CAST(" + args.get(0) + " AS INTEGER), CAST(" + args.get(1) + " AS INTEGER), CAST("
							+ args.get(2) + " AS INTEGER))";
			case "time" -> {
				if (args.size() >= 4) {
					String iv = toDuckDbInterval(args.get(3));
					String totMin = "(CAST(EXTRACT(HOUR FROM " + iv + ") AS INTEGER) * 60 + CAST(EXTRACT(MINUTE FROM "
							+ iv + ") AS INTEGER))";
					String baseTime = "MAKE_TIME(CAST(" + args.get(0) + " AS INTEGER), CAST(" + args.get(1)
							+ " AS INTEGER), CAST(" + args.get(2) + " AS DOUBLE))";
					yield "CASE WHEN (" + args.get(3) + ") IS NULL THEN CAST(" + baseTime
							+ " AS TIMETZ) ELSE CAST(CAST(" + baseTime + " AS VARCHAR) || CASE WHEN " + totMin
							+ " < 0 THEN '-' ELSE '+' END || LPAD(CAST(ABS(" + totMin
							+ ") // 60 AS VARCHAR), 2, '0') || ':' || LPAD(CAST(ABS(" + totMin
							+ ") % 60 AS VARCHAR), 2, '0') AS TIMETZ) END";
				}
				if (args.size() == 1 && call.arguments().get(0) instanceof RuntimeValueReference ref) {
					List<RuntimeExpression> dtArgs = resolveDateAndTimeArgs(ref.sourceSlot());
					if (dtArgs != null && dtArgs.size() >= 2) {
						yield emitExpression(dtArgs.get(1));
					}
				}
				yield args.size() >= 3
						? "MAKE_TIME(CAST(" + args.get(0) + " AS INTEGER), CAST(" + args.get(1) + " AS INTEGER), CAST("
								+ args.get(2) + " AS DOUBLE))"
						: "CAST(" + args.get(0) + " AS TIMETZ)";
			}
			case "date and time" -> args.size() == 1
					? "CAST(" + args.get(0) + " AS TIMESTAMPTZ)"
					: "CAST(CAST(" + args.get(0) + " AS VARCHAR) || ' ' || CAST(" + args.get(1)
							+ " AS VARCHAR) AS TIMESTAMPTZ)";
			case "duration" -> toDuckDbInterval(args.get(0));
			case "years and months duration" -> args.size() >= 2
					? "TO_MONTHS(CAST(((EXTRACT(YEAR FROM " + args.get(1) + ") - EXTRACT(YEAR FROM " + args.get(0)
							+ ")) * 12 + (EXTRACT(MONTH FROM " + args.get(1) + ") - EXTRACT(MONTH FROM " + args.get(0)
							+ "))) AS INTEGER))"
					: toDuckDbInterval(args.get(0));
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

	private String emitFlatten(RuntimeExpression argExpr, String argSql) {
		List<RuntimeExpression> flattenParts = null;
		if (argExpr instanceof RuntimeFunctionCall fc && ("append".equalsIgnoreCase(fc.function().trim())
				|| "concatenate".equalsIgnoreCase(fc.function().trim()))) {
			flattenParts = fc.arguments();
		} else if (argExpr instanceof RuntimeInvocationExpression inv && inv.function().isPresent()
				&& ("append".equalsIgnoreCase(inv.function().get().trim())
						|| "concatenate".equalsIgnoreCase(inv.function().get().trim()))) {
			flattenParts = !inv.positionalArguments().isEmpty()
					? inv.positionalArguments()
					: inv.namedArguments().stream().map(RuntimeNamedArgument::expression).toList();
		}
		if (flattenParts != null) {
			List<String> parts = new ArrayList<>();
			for (RuntimeExpression el : flattenParts) {
				if (el instanceof RuntimeListExpression nested) {
					parts.add(emitFlatten(nested, emitExpression(nested)));
				} else if (isListProducing(el)) {
					parts.add(emitExpression(el));
				} else {
					parts.add("LIST_VALUE(" + emitExpression(el) + ")");
				}
			}
			if (!parts.isEmpty()) {
				String acc = parts.get(0);
				for (int i = 1; i < parts.size(); i++) {
					acc = "LIST_CONCAT(" + acc + ", " + parts.get(i) + ")";
				}
				return acc;
			}
		}
		if (argExpr instanceof RuntimeListExpression list) {
			List<String> parts = new ArrayList<>();
			for (RuntimeExpression el : list.elements()) {
				if (el instanceof RuntimeListExpression nested) {
					parts.add(emitFlatten(nested, emitExpression(nested)));
				} else if (isListProducing(el)) {
					parts.add(emitExpression(el));
				} else {
					parts.add("LIST_VALUE(" + emitExpression(el) + ")");
				}
			}
			if (parts.isEmpty()) {
				return "CAST([] AS VARCHAR[])";
			}
			if (parts.size() == 1) {
				return parts.get(0);
			}
			String acc = parts.get(0);
			for (int i = 1; i < parts.size(); i++) {
				acc = "LIST_CONCAT(" + acc + ", " + parts.get(i) + ")";
			}
			return acc;
		}
		return "FLATTEN(" + argSql + ")";
	}

	private boolean isListProducing(RuntimeExpression e) {
		if (effectiveKind(e) == RuntimeTypeKind.LIST) {
			return true;
		}
		if (e instanceof RuntimeConditionalExpression ce) {
			return isListProducing(ce.thenExpression()) || isListProducing(ce.elseExpression());
		}
		return false;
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
		List<RuntimeTypeKind> boundTypes = new ArrayList<>();
		List<String> boundArgs = bindParameters(fn.parameters(), inv, fnParamFrame, boundTypes);
		lexicalFrames.push(boundArgs);
		lexicalTypeFrames.push(boundTypes);
		localFunctionFrames.push(fnParamFrame);
		try {
			String bodySql = emitExpression(body);
			if (fn.type().kind() == RuntimeTypeKind.LIST && effectiveKind(body) != RuntimeTypeKind.LIST
					&& effectiveKind(body) != RuntimeTypeKind.ANY) {
				return "LIST_VALUE(" + bodySql + ")";
			}
			return bodySql;
		} finally {
			localFunctionFrames.pop();
			lexicalTypeFrames.pop();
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
		List<String> args = bindParameters(fn.parameters(), inv, new LinkedHashMap<>(), new ArrayList<>());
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
			Map<Integer, RuntimeFunctionDefinition> fnParamFrame, List<RuntimeTypeKind> boundTypes) {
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
			boundTypes.add(RuntimeTypeKind.ANY);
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
				boundTypes.set(slot, p.type().kind());
			} else if (argExpr instanceof RuntimeFunctionDefinition fnArg) {
				fnParamFrame.put(slot, fnArg);
				bound.set(slot, "NULL");
				boundTypes.set(slot, RuntimeTypeKind.ANY);
			} else if (argExpr instanceof RuntimeValueReference ref && bkmBySlot.containsKey(ref.sourceSlot())
					&& bkmBySlot.get(ref.sourceSlot()).function().isPresent()) {
				fnParamFrame.put(slot, bkmBySlot.get(ref.sourceSlot()).function().get());
				bound.set(slot, "NULL");
				boundTypes.set(slot, RuntimeTypeKind.ANY);
			} else {
				bound.set(slot, "(" + emitExpression(argExpr) + ")");
				RuntimeTypeKind ak = effectiveKind(argExpr);
				boundTypes.set(slot, ak != RuntimeTypeKind.ANY ? ak : p.type().kind());
			}
		}
		return bound;
	}

	private String emitDecisionTable(RuntimeDecisionTable table, RuntimeType resultType) {
		List<String> inputExprs = new ArrayList<>();
		List<RuntimeTypeKind> inputKinds = new ArrayList<>();
		for (RuntimeDecisionTableInput in : table.inputs()) {
			inputExprs.add(emitExpression(in.expression()));
			inputKinds.add(effectiveKind(in.expression()));
		}

		if (table.hitPolicy() == RuntimeHitPolicy.COLLECT || table.hitPolicy() == RuntimeHitPolicy.RULE_ORDER
				|| table.hitPolicy() == RuntimeHitPolicy.OUTPUT_ORDER) {
			return emitCollectTable(table, inputExprs, inputKinds, resultType);
		}

		String defaultSql = table.outputs().size() == 1
				? table.outputs().get(0).defaultValue().map(this::emitExpression).orElse("NULL")
				: "NULL";

		if (table.rules().isEmpty()) {
			return defaultSql;
		}

		boolean mixedNumAndStr = false;
		if (table.outputs().size() == 1) {
			boolean hasNum = false;
			boolean hasStr = false;
			for (RuntimeDecisionTableRule rule : table.rules()) {
				RuntimeTypeKind ok = effectiveKind(rule.outputEntries().get(0));
				if (ok == RuntimeTypeKind.NUMBER) {
					hasNum = true;
				} else if (ok == RuntimeTypeKind.STRING) {
					hasStr = true;
				}
			}
			mixedNumAndStr = hasNum && hasStr;
		}

		if ((table.hitPolicy() == RuntimeHitPolicy.FIRST || table.hitPolicy() == RuntimeHitPolicy.UNIQUE)
				&& table.outputs().size() == 1) {
			Optional<SqlRangeTreeOptimizer.RangeTreePlan> plan = SqlRangeTreeOptimizer.analyze(table);
			if (plan.isPresent()) {
				List<String> ruleConditions = new ArrayList<>(table.rules().size());
				List<String> ruleOutputs = new ArrayList<>(table.rules().size());
				for (RuntimeDecisionTableRule rule : table.rules()) {
					ruleConditions.add(emitRuleCondition(rule, inputExprs, inputKinds));
					String outExpr = emitRuleOutput(rule, table);
					if (mixedNumAndStr && effectiveKind(rule.outputEntries().get(0)) == RuntimeTypeKind.NUMBER) {
						outExpr = formatDecimalAsFeelString(outExpr);
					}
					ruleOutputs.add(outExpr);
				}
				return SqlRangeTreeOptimizer.emitSqlBinaryTree(plan.get(),
						"TRY_CAST((" + inputExprs.get(0) + ") AS " + decimalType + ")", ruleConditions, ruleOutputs,
						defaultSql, v -> "CAST(" + v.toPlainString() + " AS " + decimalType + ")");
			}
		}

		StringBuilder sb = new StringBuilder("CASE");
		for (RuntimeDecisionTableRule rule : table.rules()) {
			String cond = emitRuleCondition(rule, inputExprs, inputKinds);
			String outExpr = emitRuleOutput(rule, table);
			if (mixedNumAndStr && effectiveKind(rule.outputEntries().get(0)) == RuntimeTypeKind.NUMBER) {
				outExpr = formatDecimalAsFeelString(outExpr);
			}
			sb.append(" WHEN ").append(cond).append(" THEN ").append(outExpr);
		}
		sb.append(" ELSE ").append(defaultSql).append(" END");
		return sb.toString();
	}

	private String emitCollectTable(RuntimeDecisionTable table, List<String> inputExprs,
			List<RuntimeTypeKind> inputKinds, RuntimeType resultType) {
		Optional<RuntimeAggregation> aggOpt = table.aggregation();
		if (aggOpt.isPresent()) {
			RuntimeAggregation agg = aggOpt.get();
			List<String> terms = new ArrayList<>();
			for (RuntimeDecisionTableRule rule : table.rules()) {
				String cond = emitRuleCondition(rule, inputExprs, inputKinds);
				String out = emitRuleOutput(rule, table);
				if (agg == RuntimeAggregation.COUNT) {
					terms.add("CASE WHEN (" + cond + ") IS TRUE THEN 1 ELSE 0 END");
				} else if (agg == RuntimeAggregation.SUM) {
					terms.add("CASE WHEN (" + cond + ") IS TRUE THEN TRY_CAST((" + out + ") AS " + decimalType
							+ ") ELSE NULL END");
				} else {
					terms.add("CASE WHEN (" + cond + ") IS TRUE THEN " + out + " ELSE NULL END");
				}
			}
			String defaultSql = table.outputs().size() == 1
					? table.outputs().get(0).defaultValue().map(this::emitExpression).orElse(null)
					: null;
			if (terms.isEmpty()) {
				if (agg == RuntimeAggregation.COUNT) {
					return "CAST(0 AS " + decimalType + ")";
				}
				return defaultSql != null ? defaultSql : nullLiteral(resultType);
			}
			String aggSql = switch (agg) {
				case COUNT -> "CAST((" + String.join(" + ", terms) + ") AS " + decimalType + ")";
				case SUM -> "LIST_SUM(LIST_FILTER(LIST_VALUE(" + String.join(", ", terms) + "), x -> x IS NOT NULL))";
				case MIN -> "LIST_MIN(LIST_FILTER(LIST_VALUE(" + String.join(", ", terms) + "), x -> x IS NOT NULL))";
				case MAX -> "LIST_MAX(LIST_FILTER(LIST_VALUE(" + String.join(", ", terms) + "), x -> x IS NOT NULL))";
			};
			if (defaultSql != null && agg != RuntimeAggregation.COUNT) {
				return "COALESCE(" + aggSql + ", " + defaultSql + ")";
			}
			return aggSql;
		}
		List<RuntimeDecisionTableRule> orderedRules = table.rules();
		if (table.hitPolicy() == RuntimeHitPolicy.OUTPUT_ORDER && table.outputs().size() == 1
				&& table.outputs().get(0).allowedValues().isPresent()) {
			List<String> priorityOrder = new ArrayList<>();
			for (RuntimeUnaryTest t : table.outputs().get(0).allowedValues().get().tests()) {
				if (t instanceof RuntimeComparisonUnaryTest cmp) {
					priorityOrder.add(emitExpression(cmp.endpoint()));
				} else if (t instanceof RuntimeExpressionUnaryTest et) {
					priorityOrder.add(emitExpression(et.expression()));
				}
			}
			if (!priorityOrder.isEmpty()) {
				List<RuntimeDecisionTableRule> sorted = new ArrayList<>(table.rules());
				sorted.sort(Comparator.comparingInt(r -> {
					String outSql = emitRuleOutput(r, table);
					int idx = priorityOrder.indexOf(outSql);
					return idx >= 0 ? idx : Integer.MAX_VALUE;
				}));
				orderedRules = sorted;
			}
		}
		List<String> items = new ArrayList<>();
		for (RuntimeDecisionTableRule rule : orderedRules) {
			items.add("CASE WHEN (" + emitRuleCondition(rule, inputExprs, inputKinds) + ") IS TRUE THEN "
					+ emitRuleOutput(rule, table) + " ELSE NULL END");
		}
		return "LIST_FILTER(LIST_VALUE(" + String.join(", ", items) + "), x -> x IS NOT NULL)";
	}

	private String emitRuleCondition(RuntimeDecisionTableRule rule, List<String> inputExprs,
			List<RuntimeTypeKind> inputKinds) {
		List<String> parts = new ArrayList<>();
		for (int i = 0; i < rule.inputEntries().size() && i < inputExprs.size(); i++) {
			RuntimeUnaryTests set = rule.inputEntries().get(i);
			if (set.wildcard()) {
				continue;
			}
			RuntimeTypeKind tk = i < inputKinds.size() ? inputKinds.get(i) : RuntimeTypeKind.ANY;
			String pred = emitUnaryTests(inputExprs.get(i), tk, set);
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

	private String emitUnaryTests(String target, RuntimeTypeKind targetKind, RuntimeUnaryTests set) {
		if (set.wildcard()) {
			return "TRUE";
		}
		if (set.tests().size() >= 2 && targetKind != RuntimeTypeKind.LIST) {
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
			clauses.add("(" + emitSingleUnaryTest(target, targetKind, t) + ")");
		}
		String combined = clauses.isEmpty() ? "FALSE" : String.join(" OR ", clauses);
		return set.negated() ? "(NOT (" + combined + "))" : combined;
	}

	private String emitSingleUnaryTest(String target, RuntimeTypeKind targetKind, RuntimeUnaryTest test) {
		if (test instanceof RuntimeComparisonUnaryTest cmp) {
			String rhs = emitExpression(cmp.endpoint());
			RuntimeTypeKind rhsKind = effectiveKind(cmp.endpoint());
			if (targetKind == RuntimeTypeKind.LIST && rhsKind != RuntimeTypeKind.LIST
					&& cmp.operator() == RuntimeUnaryTestOperator.EQUAL) {
				return "LIST_CONTAINS(" + target + ", " + rhs + ")";
			}
			if (targetKind != RuntimeTypeKind.LIST && rhsKind == RuntimeTypeKind.LIST
					&& cmp.operator() == RuntimeUnaryTestOperator.EQUAL) {
				return "LIST_CONTAINS(" + rhs + ", " + target + ")";
			}
			String t = rhsKind == RuntimeTypeKind.NUMBER ? "TRY_CAST((" + target + ") AS " + decimalType + ")" : target;
			if (isDurationKind(targetKind) || isDurationKind(rhsKind)) {
				t = toDuckDbInterval(target);
				rhs = toDuckDbInterval(rhs);
			}
			return switch (cmp.operator()) {
				case EQUAL -> "(" + t + ") IS NOT DISTINCT FROM (" + rhs + ")";
				case NOT_EQUAL -> "(" + t + ") IS DISTINCT FROM (" + rhs + ")";
				case LESS -> "(" + t + ") < (" + rhs + ")";
				case LESS_EQUAL -> "(" + t + ") <= (" + rhs + ")";
				case GREATER -> "(" + t + ") > (" + rhs + ")";
				case GREATER_EQUAL -> "(" + t + ") >= (" + rhs + ")";
			};
		}
		if (test instanceof RuntimeRangeUnaryTest rng) {
			RuntimeRangeExpression r = rng.range();
			boolean numericRange = r.lower().map(e -> effectiveKind(e) == RuntimeTypeKind.NUMBER).orElse(false)
					|| r.upper().map(e -> effectiveKind(e) == RuntimeTypeKind.NUMBER).orElse(false);
			String t = numericRange ? "TRY_CAST((" + target + ") AS " + decimalType + ")" : target;
			List<String> bounds = new ArrayList<>();
			r.lower().ifPresent(
					lo -> bounds.add("(" + t + ") " + (r.lowerBoundary() == RuntimeRangeBoundary.CLOSED ? ">=" : ">")
							+ " (" + emitExpression(lo) + ")"));
			r.upper().ifPresent(
					hi -> bounds.add("(" + t + ") " + (r.upperBoundary() == RuntimeRangeBoundary.CLOSED ? "<=" : "<")
							+ " (" + emitExpression(hi) + ")"));
			return bounds.isEmpty() ? "TRUE" : String.join(" AND ", bounds);
		}
		if (test instanceof RuntimeExpressionUnaryTest exprTest) {
			String rhs = emitExpression(exprTest.expression());
			RuntimeTypeKind rhsKind = effectiveKind(exprTest.expression());
			if (targetKind == RuntimeTypeKind.LIST && rhsKind != RuntimeTypeKind.LIST) {
				return "LIST_CONTAINS(" + target + ", " + rhs + ")";
			}
			if (targetKind != RuntimeTypeKind.LIST && rhsKind == RuntimeTypeKind.LIST) {
				return "LIST_CONTAINS(" + rhs + ", " + target + ")";
			}
			return "(" + target + ") IS NOT DISTINCT FROM (" + rhs + ")";
		}
		return "TRUE";
	}

	private static String formatDecimalAsFeelString(String exprSql) {
		return "REGEXP_REPLACE(REGEXP_REPLACE(CAST(" + exprSql
				+ " AS VARCHAR), '(\\.\\d*?[1-9])0+$', '\\1'), '\\.0+$', '')";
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
			case DURATION -> toDuckDbInterval(stringLiteral(stripQuotes(c.value())));
			default -> stringLiteral(stripQuotes(c.value()));
		};
	}

	private String nullLiteral(RuntimeType type) {
		if (type == null || type.kind() == RuntimeTypeKind.ANY || type.kind() == RuntimeTypeKind.NULL) {
			return "NULL";
		}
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
