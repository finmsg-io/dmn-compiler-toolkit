package io.finmsg.dmn.generator.flinksql;

import io.finmsg.dmn.ir.*;
import io.finmsg.dmn.ir.sql.SqlRangeTreeOptimizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;

/**
 * Lowers DMN Runtime IR expressions and decision tables into pure, stateless
 * Apache Flink SQL expressions.
 */
final class FlinkSqlExpressionEmitter {

	record UnnestStep(String resultCol, String fromClause, String aggExpr, String whereClause, String customSubquery) {
	}

	private final Map<Integer, String> slotNames;
	private final Map<Integer, RuntimeBkm> bkmBySlot;
	private final Map<Integer, Map<String, RuntimeFunctionDefinition>> contextFunctionsBySlot;
	private final DmnFlinkSqlGeneratorOptions options;
	private final Map<Integer, RuntimeFunctionDefinition> localFunctions = new HashMap<>();
	private final List<UnnestStep> pendingUnnests = new ArrayList<>();
	private int unnestSeq = 0;

	List<UnnestStep> drainPendingUnnests() {
		if (pendingUnnests.isEmpty()) {
			return List.of();
		}
		List<UnnestStep> copy = List.copyOf(pendingUnnests);
		pendingUnnests.clear();
		return copy;
	}

	private String registerUnnest(String fromClause, String aggExpr, String whereClause) {
		String col = "__dmn_un_" + (++unnestSeq);
		pendingUnnests.add(new UnnestStep(col, fromClause, aggExpr, whereClause, null));
		return FlinkSqlTypeMapper.quoteIdentifier(col);
	}

	FlinkSqlExpressionEmitter(Map<Integer, String> slotNames, Map<Integer, RuntimeBkm> bkmBySlot,
			DmnFlinkSqlGeneratorOptions options) {
		this(slotNames, bkmBySlot, Map.of(), options);
	}

	FlinkSqlExpressionEmitter(Map<Integer, String> slotNames, Map<Integer, RuntimeBkm> bkmBySlot,
			Map<Integer, Map<String, RuntimeFunctionDefinition>> contextFunctionsBySlot,
			DmnFlinkSqlGeneratorOptions options) {
		this.slotNames = slotNames;
		this.bkmBySlot = bkmBySlot;
		this.contextFunctionsBySlot = contextFunctionsBySlot;
		this.options = options;
	}

	String emitDecision(RuntimeDecision decision) {
		if (decision.decisionTable().isPresent()) {
			return emitDecisionTable(decision.decisionTable().get(), Map.of());
		}
		if (decision.expression().isPresent()) {
			RuntimeExpression expr = decision.expression().get();
			if (expr instanceof RuntimeFunctionDefinition) {
				// Function-valued decisions are registered in bkmBySlot for static
				// beta-reduction at call sites.
				return "CAST(NULL AS STRING)";
			}
			String sql = emitExpression(expr, Map.of());
			if (decision.type().kind() != RuntimeTypeKind.LIST && decision.type().kind() != RuntimeTypeKind.ANY
					&& expr.type().kind() == RuntimeTypeKind.LIST) {
				return "(" + sql + ")[1]";
			}
			return sql;
		}
		return "CAST(NULL AS " + FlinkSqlTypeMapper.toFlinkSqlType(decision.type(), options) + ")";
	}

	String emitExpression(RuntimeExpression expr, Map<Integer, String> localBindings) {
		if (expr instanceof RuntimeConstant c) {
			return emitConstant(c);
		}
		if (expr instanceof RuntimeValueReference ref) {
			String name = slotNames.get(ref.sourceSlot());
			if (name == null) {
				throw new UnsupportedFlinkSqlException("Unresolved value slot: " + ref.sourceSlot());
			}
			return FlinkSqlTypeMapper.quoteIdentifier(name);
		}
		if (expr instanceof RuntimeLocalReference local) {
			String bound = localBindings.get(local.localSlot());
			if (bound == null) {
				throw new UnsupportedFlinkSqlException("Unbound local slot: " + local.localSlot());
			}
			return bound;
		}
		if (expr instanceof RuntimePathExpression path) {
			return emitPath(path, localBindings);
		}
		if (expr instanceof RuntimeUnaryExpression unary) {
			String operand = emitExpression(unary.operand(), localBindings);
			return switch (unary.operator()) {
				case NEGATE -> "(-(" + operand + "))";
				case NOT -> "(NOT (" + operand + "))";
				default -> "(" + operand + ")";
			};
		}
		if (expr instanceof RuntimeBinaryExpression bin) {
			return emitBinary(bin, localBindings);
		}
		if (expr instanceof RuntimeConditionalExpression cond) {
			String c = emitExpression(cond.condition(), localBindings);
			String t = emitExpression(cond.thenExpression(), localBindings);
			String e = emitExpression(cond.elseExpression(), localBindings);
			if (cond.thenExpression() instanceof RuntimeConstant tc && tc.kind() == RuntimeConstantKind.NULL
					&& cond.elseExpression().type().kind() != RuntimeTypeKind.ANY
					&& cond.elseExpression().type().kind() != RuntimeTypeKind.NULL) {
				t = "CAST(NULL AS " + FlinkSqlTypeMapper.toFlinkSqlType(cond.elseExpression().type(), options) + ")";
			} else if (cond.elseExpression() instanceof RuntimeConstant ec && ec.kind() == RuntimeConstantKind.NULL
					&& cond.thenExpression().type().kind() != RuntimeTypeKind.ANY
					&& cond.thenExpression().type().kind() != RuntimeTypeKind.NULL) {
				e = "CAST(NULL AS " + FlinkSqlTypeMapper.toFlinkSqlType(cond.thenExpression().type(), options) + ")";
			} else if (cond.elseExpression() instanceof RuntimeListExpression emptyElse
					&& emptyElse.elements().isEmpty()) {
				RuntimeType thenElem = inferListElementType(cond.thenExpression());
				if (thenElem != null) {
					e = emptyArraySql(FlinkSqlTypeMapper.toFlinkSqlType(thenElem, options));
				}
			} else if (cond.thenExpression() instanceof RuntimeListExpression emptyThen
					&& emptyThen.elements().isEmpty()) {
				RuntimeType elseElem = inferListElementType(cond.elseExpression());
				if (elseElem != null) {
					t = emptyArraySql(FlinkSqlTypeMapper.toFlinkSqlType(elseElem, options));
				}
			}
			return "(CASE WHEN (" + c + ") THEN (" + t + ") ELSE (" + e + ") END)";
		}
		if (expr instanceof RuntimeBetweenExpression between) {
			String v = emitExpression(between.value(), localBindings);
			String lo = emitExpression(between.lower(), localBindings);
			String hi = emitExpression(between.upper(), localBindings);
			return "((" + v + ") >= (" + lo + ") AND (" + v + ") <= (" + hi + "))";
		}
		if (expr instanceof RuntimeInExpression inExpr) {
			String v = emitExpression(inExpr.value(), localBindings);
			return emitUnaryTests(v, inExpr.tests(), localBindings);
		}
		if (expr instanceof RuntimeFunctionCall call) {
			return emitBuiltinCall(call.function(), call.arguments(), localBindings);
		}
		if (expr instanceof RuntimeInvocationExpression inv) {
			return emitInvocation(inv, localBindings);
		}
		if (expr instanceof RuntimeContextExpression ctx) {
			return emitContext(ctx, localBindings);
		}
		if (expr instanceof RuntimeListExpression list) {
			return emitList(list, localBindings);
		}
		if (expr instanceof RuntimeFilterExpression filter) {
			return emitFilter(filter, localBindings);
		}
		if (expr instanceof RuntimeQuantifiedExpression quant) {
			return emitQuantified(quant, localBindings);
		}
		if (expr instanceof RuntimeForExpression forExpr) {
			return emitFor(forExpr, localBindings);
		}
		throw new UnsupportedFlinkSqlException(
				"Unsupported expression in pure Flink SQL: " + expr.getClass().getSimpleName());
	}

	private String emitPath(RuntimePathExpression path, Map<Integer, String> localBindings) {
		String target = emitExpression(path.source(), localBindings);
		String field = path.member();
		RuntimeTypeKind srcKind = path.source().type().kind();
		if (srcKind == RuntimeTypeKind.DATE || srcKind == RuntimeTypeKind.DATE_TIME
				|| srcKind == RuntimeTypeKind.TIME) {
			String temporalTarget = srcKind == RuntimeTypeKind.DATE_TIME
					? "CAST(REPLACE(SUBSTRING(CAST(" + target + " AS STRING), 1, 19), 'T', ' ') AS TIMESTAMP)"
					: target;
			return switch (field) {
				case "year" -> "CAST(EXTRACT(YEAR FROM " + temporalTarget + ") AS " + options.decimalTypeSql() + ")";
				case "month" -> "CAST(EXTRACT(MONTH FROM " + temporalTarget + ") AS " + options.decimalTypeSql() + ")";
				case "day" -> "CAST(EXTRACT(DAY FROM " + temporalTarget + ") AS " + options.decimalTypeSql() + ")";
				case "hour" -> "CAST(EXTRACT(HOUR FROM " + temporalTarget + ") AS " + options.decimalTypeSql() + ")";
				case "minute" ->
					"CAST(EXTRACT(MINUTE FROM " + temporalTarget + ") AS " + options.decimalTypeSql() + ")";
				case "second" ->
					"CAST(EXTRACT(SECOND FROM " + temporalTarget + ") AS " + options.decimalTypeSql() + ")";
				case "time offset" -> emitIsoOffsetSeconds(target);
				case "weekday" -> "CAST(CASE WHEN DAYOFWEEK(" + temporalTarget + ") = 1 THEN 7 ELSE DAYOFWEEK("
						+ temporalTarget + ") - 1 END AS " + options.decimalTypeSql() + ")";
				default -> throw new UnsupportedFlinkSqlException("Unsupported temporal field: " + field);
			};
		}
		if (srcKind == RuntimeTypeKind.YEARS_MONTHS_DURATION) {
			String decType = options.decimalTypeSql();
			return switch (field) {
				case "years" -> "CAST(TRUNCATE((" + target + ") / 12, 0) AS " + decType + ")";
				case "months" -> "CAST(MOD(CAST(" + target + " AS BIGINT), 12) AS " + decType + ")";
				default -> throw new UnsupportedFlinkSqlException("Unsupported years-months duration field: " + field);
			};
		}
		if (srcKind == RuntimeTypeKind.DAYS_TIME_DURATION || srcKind == RuntimeTypeKind.DURATION) {
			String decType = options.decimalTypeSql();
			return switch (field) {
				case "days" -> "CAST(TRUNCATE((" + target + ") / 86400, 0) AS " + decType + ")";
				case "hours" ->
					"CAST(MOD(CAST(TRUNCATE((" + target + ") / 3600, 0) AS BIGINT), 24) AS " + decType + ")";
				case "minutes" ->
					"CAST(MOD(CAST(TRUNCATE((" + target + ") / 60, 0) AS BIGINT), 60) AS " + decType + ")";
				case "seconds" -> "CAST(MOD(CAST(" + target + " AS BIGINT), 60) AS " + decType + ")";
				default -> throw new UnsupportedFlinkSqlException("Unsupported days-time duration field: " + field);
			};
		}
		if (srcKind == RuntimeTypeKind.LIST) {
			RuntimeType elemType = path.source().type().elementType();
			UnnestBinding ub = buildUnnestBinding(target, elemType, "_pt_" + (unnestSeq + 1), "_pe_" + (unnestSeq + 1));
			String projExpr = ub.elementSql() + "." + FlinkSqlTypeMapper.quoteIdentifier(field);
			RuntimeType outElemType = path.type().elementType() != null
					? path.type().elementType()
					: RuntimeType.scalar(RuntimeTypeKind.STRING);
			String emptySql = emptyArraySql(FlinkSqlTypeMapper.toFlinkSqlType(outElemType, options));
			return registerUnnest(ub.fromClause(), "COALESCE(ARRAY_AGG(" + projExpr + "), " + emptySql + ")", null);
		}
		return "(" + target + ")." + FlinkSqlTypeMapper.quoteIdentifier(field);
	}

	private String emitContext(RuntimeContextExpression ctx, Map<Integer, String> localBindings) {
		Map<Integer, String> ctxLocals = new HashMap<>(localBindings);
		List<RuntimeContextEntry> namedEntries = new ArrayList<>();
		List<String> namedSqls = new ArrayList<>();
		for (int i = 0; i < ctx.entries().size(); i++) {
			RuntimeContextEntry entry = ctx.entries().get(i);
			if (entry.expression() instanceof RuntimeFunctionDefinition fn) {
				if (entry.localSlot() >= 0) {
					localFunctions.put(entry.localSlot(), fn);
				}
				continue;
			}
			String valSql = emitExpression(entry.expression(), ctxLocals);
			if (entry.localSlot() >= 0) {
				ctxLocals.put(entry.localSlot(), "(" + valSql + ")");
			}
			if (entry.name().isEmpty() && i == ctx.entries().size() - 1) {
				return valSql;
			}
			namedEntries.add(entry);
			namedSqls.add(valSql);
		}
		if (namedEntries.isEmpty()) {
			return "CAST(NULL AS STRING)";
		}
		StringJoiner vals = new StringJoiner(", ", "ROW(", ")");
		StringJoiner types = new StringJoiner(", ", "ROW<", ">");
		for (int i = 0; i < namedEntries.size(); i++) {
			RuntimeContextEntry entry = namedEntries.get(i);
			vals.add(namedSqls.get(i));
			types.add(FlinkSqlTypeMapper.quoteIdentifier(entry.name()) + " "
					+ FlinkSqlTypeMapper.toFlinkSqlType(entry.expression().type(), options));
		}
		return "CAST(" + vals + " AS " + types + ")";
	}

	private String emitList(RuntimeListExpression list, Map<Integer, String> localBindings) {
		if (list.elements().isEmpty()) {
			RuntimeType elemType = list.type().elementType() != null
					? list.type().elementType()
					: RuntimeType.scalar(RuntimeTypeKind.STRING);
			return emptyArraySql(FlinkSqlTypeMapper.toFlinkSqlType(elemType, options));
		}
		StringJoiner elems = new StringJoiner(", ", "ARRAY[", "]");
		for (RuntimeExpression elem : list.elements()) {
			elems.add(emitExpression(elem, localBindings));
		}
		return elems.toString();
	}

	private String emitConstant(RuntimeConstant c) {
		return switch (c.kind()) {
			case NULL -> (c.type().kind() == RuntimeTypeKind.ANY || c.type().kind() == RuntimeTypeKind.NULL)
					? "NULL"
					: "CAST(NULL AS " + FlinkSqlTypeMapper.toFlinkSqlType(c.type(), options) + ")";
			case BOOLEAN -> Boolean.parseBoolean(c.value()) ? "TRUE" : "FALSE";
			case NUMBER -> "CAST(" + c.value() + " AS " + options.decimalTypeSql() + ")";
			case STRING -> FlinkSqlTypeMapper.quoteStringLiteral(c.value());
			case DATE -> "DATE " + FlinkSqlTypeMapper.quoteStringLiteral(c.value());
			case TIME -> "TIME " + FlinkSqlTypeMapper.quoteStringLiteral(c.value());
			case DATE_TIME -> "TIMESTAMP " + FlinkSqlTypeMapper.quoteStringLiteral(c.value().replace('T', ' '));
			case DURATION -> throw new UnsupportedFlinkSqlException("Duration literal requires hybrid fallback");
		};
	}

	private String emitBinary(RuntimeBinaryExpression bin, Map<Integer, String> localBindings) {
		if (bin.operator() == RuntimeBinaryOperator.ADD || bin.operator() == RuntimeBinaryOperator.SUBTRACT) {
			if (bin.right() instanceof RuntimeConstant rc && rc.kind() == RuntimeConstantKind.DURATION) {
				return emitTemporalDurationArithmetic(emitExpression(bin.left(), localBindings), rc.value(),
						bin.operator() == RuntimeBinaryOperator.SUBTRACT);
			}
			if (bin.operator() == RuntimeBinaryOperator.ADD && bin.left() instanceof RuntimeConstant lc
					&& lc.kind() == RuntimeConstantKind.DURATION) {
				return emitTemporalDurationArithmetic(emitExpression(bin.right(), localBindings), lc.value(), false);
			}
		}
		String l = emitExpression(bin.left(), localBindings);
		String r = emitExpression(bin.right(), localBindings);
		if (bin.operator() == RuntimeBinaryOperator.SUBTRACT && bin.left().type().kind() == RuntimeTypeKind.DATE_TIME
				&& bin.right().type().kind() == RuntimeTypeKind.DATE_TIME) {
			return "CAST((" + emitIsoEpochSeconds(l) + ") - (" + emitIsoEpochSeconds(r) + ") AS "
					+ options.decimalTypeSql() + ")";
		}
		boolean isStringAdd = bin.operator() == RuntimeBinaryOperator.ADD
				&& (bin.type().kind() == RuntimeTypeKind.STRING || bin.left().type().kind() == RuntimeTypeKind.STRING
						|| bin.right().type().kind() == RuntimeTypeKind.STRING
						|| (bin.left() instanceof RuntimeConstant lc && lc.kind() == RuntimeConstantKind.STRING)
						|| (bin.right() instanceof RuntimeConstant rc && rc.kind() == RuntimeConstantKind.STRING)
						|| looksLikeStringSql(l) || looksLikeStringSql(r));
		if (isStringAdd) {
			return "CONCAT(CAST(" + l + " AS STRING), CAST(" + r + " AS STRING))";
		}
		return switch (bin.operator()) {
			case ADD -> "((" + l + ") + (" + r + "))";
			case SUBTRACT -> "((" + l + ") - (" + r + "))";
			case MULTIPLY -> "((" + l + ") * (" + r + "))";
			case DIVIDE -> "(CASE WHEN (" + r + ") = 0 THEN CAST(NULL AS DOUBLE) ELSE (CAST(" + l
					+ " AS DOUBLE) / CAST(" + r + " AS DOUBLE)) END)";
			case POWER -> "POWER(CAST(" + l + " AS DOUBLE), CAST(" + r + " AS DOUBLE))";
			case EQUAL -> {
				boolean leftNull = bin.left() instanceof RuntimeConstant lc && lc.kind() == RuntimeConstantKind.NULL;
				boolean rightNull = bin.right() instanceof RuntimeConstant rc && rc.kind() == RuntimeConstantKind.NULL;
				if (leftNull && rightNull) {
					yield "TRUE";
				}
				if (leftNull) {
					yield "((" + r + ") IS NULL)";
				}
				if (rightNull) {
					yield "((" + l + ") IS NULL)";
				}
				yield "((" + l + ") = (" + r + "))";
			}
			case NOT_EQUAL -> {
				boolean leftNull = bin.left() instanceof RuntimeConstant lc && lc.kind() == RuntimeConstantKind.NULL;
				boolean rightNull = bin.right() instanceof RuntimeConstant rc && rc.kind() == RuntimeConstantKind.NULL;
				if (leftNull && rightNull) {
					yield "FALSE";
				}
				if (leftNull) {
					yield "((" + r + ") IS NOT NULL)";
				}
				if (rightNull) {
					yield "((" + l + ") IS NOT NULL)";
				}
				yield "((" + l + ") <> (" + r + "))";
			}
			case LESS -> "((" + l + ") < (" + r + "))";
			case LESS_EQUAL -> "((" + l + ") <= (" + r + "))";
			case GREATER -> "((" + l + ") > (" + r + "))";
			case GREATER_EQUAL -> "((" + l + ") >= (" + r + "))";
			case AND -> "((" + l + ") AND (" + r + "))";
			case OR -> "((" + l + ") OR (" + r + "))";
		};
	}

	private String emitBuiltinCall(String functionName, List<RuntimeExpression> argExprs,
			Map<Integer, String> localBindings) {
		Optional<RuntimeBuiltinOperation> opOpt = RuntimeBuiltinOperation.find(functionName);
		if (opOpt.isEmpty()) {
			throw new UnsupportedFlinkSqlException("Unsupported function call in pure Flink SQL: " + functionName);
		}
		if (opOpt.get() == RuntimeBuiltinOperation.SORT) {
			return emitSort(argExprs, localBindings);
		}
		List<String> args = argExprs.stream().map(a -> emitExpression(a, localBindings)).toList();
		String decType = options.decimalTypeSql();
		return switch (opOpt.get()) {
			case NOT -> "(NOT (" + args.get(0) + "))";
			case ABS -> "ABS(" + args.get(0) + ")";
			case FLOOR -> args.size() == 1
					? "FLOOR(" + args.get(0) + ")"
					: "(FLOOR((" + args.get(0) + ") * POWER(10, CAST(" + args.get(1) + " AS INT))) / POWER(10, CAST("
							+ args.get(1) + " AS INT)))";
			case CEILING -> args.size() == 1
					? "CEIL(" + args.get(0) + ")"
					: "(CEIL((" + args.get(0) + ") * POWER(10, CAST(" + args.get(1) + " AS INT))) / POWER(10, CAST("
							+ args.get(1) + " AS INT)))";
			case MODULO -> "((" + args.get(0) + ") - (" + args.get(1) + ") * FLOOR((" + args.get(0) + ") / ("
					+ args.get(1) + ")))";
			case DECIMAL, ROUND_HALF_EVEN -> "ROUND(" + args.get(0) + ", CAST(" + args.get(1) + " AS INT))";
			case ROUND_HALF_UP -> "ROUND(" + args.get(0) + ", CAST(" + args.get(1) + " AS INT))";
			case ROUND_HALF_DOWN -> "ROUND(" + args.get(0) + ", CAST(" + args.get(1) + " AS INT))";
			case ROUND_DOWN -> "TRUNCATE(" + args.get(0) + ", CAST(" + args.get(1) + " AS INT))";
			case ROUND_UP -> "(CASE WHEN (" + args.get(0) + ") >= 0 THEN (CEIL((" + args.get(0) + ") * POWER(10, CAST("
					+ args.get(1) + " AS INT))) / POWER(10, CAST(" + args.get(1) + " AS INT))) ELSE (FLOOR(("
					+ args.get(0) + ") * POWER(10, CAST(" + args.get(1) + " AS INT))) / POWER(10, CAST(" + args.get(1)
					+ " AS INT))) END)";
			case SQRT -> "(CASE WHEN (" + args.get(0) + ") < 0 THEN CAST(NULL AS " + decType + ") ELSE CAST(SQRT(CAST("
					+ args.get(0) + " AS DOUBLE)) AS " + decType + ") END)";
			case EXP -> "CAST(EXP(CAST(" + args.get(0) + " AS DOUBLE)) AS " + decType + ")";
			case LOG -> "(CASE WHEN (" + args.get(0) + ") <= 0 THEN CAST(NULL AS " + decType + ") ELSE CAST(LN(CAST("
					+ args.get(0) + " AS DOUBLE)) AS " + decType + ") END)";
			case EVEN -> "(MOD(CAST(" + args.get(0) + " AS BIGINT), 2) = 0)";
			case ODD -> "(MOD(CAST(" + args.get(0) + " AS BIGINT), 2) <> 0)";
			case STRING_LENGTH ->
				"CAST(CHAR_LENGTH(" + unwrapScalar(argExprs.get(0), args.get(0)) + ") AS " + decType + ")";
			case UPPER_CASE -> "UPPER(" + unwrapScalar(argExprs.get(0), args.get(0)) + ")";
			case LOWER_CASE -> "LOWER(" + unwrapScalar(argExprs.get(0), args.get(0)) + ")";
			case SUBSTRING -> args.size() == 2
					? "SUBSTRING(" + args.get(0) + ", CAST(" + args.get(1) + " AS INT))"
					: "SUBSTRING(" + args.get(0) + ", CAST(" + args.get(1) + " AS INT), CAST(" + args.get(2)
							+ " AS INT))";
			case SUBSTRING_BEFORE ->
				"(CASE WHEN POSITION(" + args.get(1) + " IN " + args.get(0) + ") > 0 THEN SUBSTRING(" + args.get(0)
						+ ", 1, POSITION(" + args.get(1) + " IN " + args.get(0) + ") - 1) ELSE '' END)";
			case SUBSTRING_AFTER -> "(CASE WHEN POSITION(" + args.get(1) + " IN " + args.get(0)
					+ ") > 0 THEN SUBSTRING(" + args.get(0) + ", POSITION(" + args.get(1) + " IN " + args.get(0)
					+ ") + CHAR_LENGTH(" + args.get(1) + ")) ELSE '' END)";
			case CONTAINS -> "(POSITION(" + args.get(1) + " IN " + args.get(0) + ") > 0)";
			case STARTS_WITH -> "(LEFT(" + args.get(0) + ", CHAR_LENGTH(" + args.get(1) + ")) = " + args.get(1) + ")";
			case ENDS_WITH -> "(RIGHT(" + args.get(0) + ", CHAR_LENGTH(" + args.get(1) + ")) = " + args.get(1) + ")";
			case MATCHES -> args.size() == 2
					? "REGEXP(" + args.get(0) + ", " + args.get(1) + ")"
					: throwUnsupported("matches() with flags");
			case REPLACE -> emitReplace(argExprs, args);
			case SPLIT -> "SPLIT(" + args.get(0) + ", " + args.get(1) + ")";
			case STRING -> {
				RuntimeType argType = inferExprType(argExprs.get(0));
				if (argType.kind() == RuntimeTypeKind.NUMBER) {
					String a = args.get(0);
					yield "(CASE WHEN (" + a + ") IS NULL THEN CAST(NULL AS STRING) WHEN (" + a + ") = FLOOR(" + a
							+ ") THEN CAST(CAST(" + a + " AS BIGINT) AS STRING) ELSE TRIM(TRAILING '0' FROM CAST(" + a
							+ " AS STRING)) END)";
				}
				if (argType.kind() == RuntimeTypeKind.BOOLEAN) {
					String a = args.get(0);
					yield "(CASE WHEN (" + a + ") IS NULL THEN CAST(NULL AS STRING) WHEN (" + a
							+ ") THEN 'true' ELSE 'false' END)";
				}
				yield "CAST(" + args.get(0) + " AS STRING)";
			}
			case NUMBER -> args.size() == 1
					? "CAST(" + args.get(0) + " AS " + decType + ")"
					: throwUnsupported("multi-arg number()");
			case DATE -> args.size() == 1
					? "CAST(SUBSTRING(CAST(" + args.get(0) + " AS STRING), 1, 10) AS DATE)"
					: args.size() == 3
							? "TO_DATE(CONCAT(LPAD(CAST(CAST(" + args.get(0)
									+ " AS INT) AS STRING), 4, '0'), '-', LPAD(CAST(CAST(" + args.get(1)
									+ " AS INT) AS STRING), 2, '0'), '-', LPAD(CAST(CAST(" + args.get(2)
									+ " AS INT) AS STRING), 2, '0')))"
							: throwUnsupported("date() arity " + args.size());
			case DATE_AND_TIME -> args.size() == 1
					? "CAST(" + args.get(0) + " AS STRING)"
					: args.size() == 2
							? "CONCAT(CAST(" + args.get(0) + " AS STRING), 'T', CAST(" + args.get(1) + " AS STRING))"
							: throwUnsupported("date and time() arity " + args.size());
			case TIME -> emitTimeBuiltin(args);
			case DURATION -> args.size() == 1
					? emitParseIsoDurationSeconds(args.get(0))
					: throwUnsupported("duration() arity " + args.size());
			case YEARS_AND_MONTHS_DURATION -> args.size() == 2
					? emitYearsAndMonthsDuration(args.get(0), args.get(1))
					: throwUnsupported("years and months duration() arity " + args.size());
			case TODAY -> "CURRENT_DATE";
			case NOW -> "CURRENT_TIMESTAMP";
			case DAY_OF_YEAR ->
				"CAST(DAYOFYEAR(TRY_CAST(CAST(" + args.get(0) + " AS STRING) AS DATE)) AS " + decType + ")";
			case WEEK_OF_YEAR -> "CAST(WEEK(TRY_CAST(CAST(" + args.get(0) + " AS STRING) AS DATE)) AS " + decType + ")";
			case DAY_OF_WEEK ->
				"DATE_FORMAT(CAST(TRY_CAST(CAST(" + args.get(0) + " AS STRING) AS DATE) AS TIMESTAMP), 'EEEE')";
			case MONTH_OF_YEAR ->
				"DATE_FORMAT(CAST(TRY_CAST(CAST(" + args.get(0) + " AS STRING) AS DATE) AS TIMESTAMP), 'MMMM')";
			case COUNT -> "CAST(CARDINALITY(" + args.get(0) + ") AS " + decType + ")";
			case LIST_CONTAINS -> emitListContains(argExprs.get(0), argExprs.get(1), args.get(0), args.get(1));
			case DISTINCT_VALUES -> "ARRAY_DISTINCT(" + args.get(0) + ")";
			case REVERSE -> "ARRAY_REVERSE(" + args.get(0) + ")";
			case UNION -> args.size() == 1
					? "ARRAY_DISTINCT(" + args.get(0) + ")"
					: args.stream().reduce((a, b) -> "ARRAY_UNION(" + a + ", " + b + ")").orElseThrow();
			case CONCATENATE -> args.size() == 1 ? args.get(0) : "ARRAY_CONCAT(" + String.join(", ", args) + ")";
			case STRING_JOIN -> args.size() == 1
					? "ARRAY_JOIN(" + args.get(0) + ", '')"
					: args.size() == 2
							? "ARRAY_JOIN(" + args.get(0) + ", COALESCE(" + args.get(1) + ", ''))"
							: throwUnsupported("string join() with prefix/suffix");
			case SUBLIST -> args.size() == 2
					? "ARRAY_SLICE(" + args.get(0) + ", CAST(" + args.get(1) + " AS INT))"
					: "ARRAY_SLICE(" + args.get(0) + ", CAST(" + args.get(1) + " AS INT), CAST(" + args.get(1)
							+ " AS INT) + CAST(" + args.get(2) + " AS INT) - 1)";
			case APPEND ->
				"ARRAY_CONCAT(" + args.get(0) + ", ARRAY[" + String.join(", ", args.subList(1, args.size())) + "])";
			case REMOVE -> emitRemove(args.get(0), args.get(1));
			case INSERT_BEFORE -> emitInsertBefore(args.get(0), args.get(1), args.get(2));
			case FLATTEN -> emitFlatten(argExprs.get(0), args.get(0), localBindings);
			case SUM -> emitSum(argExprs, args, localBindings);
			case MEAN -> emitMean(argExprs, args);
			case GET_VALUE -> emitGetValue(argExprs.get(0), argExprs.get(1), args.get(0), args.get(1));
			case INDEX_OF -> emitIndexOf(args.get(0), args.get(1));
			case MIN -> args.size() == 1 && argExprs.get(0).type().kind() == RuntimeTypeKind.LIST
					? "ARRAY_SORT(" + args.get(0) + ")[1]"
					: "LEAST(" + String.join(", ", args) + ")";
			case MAX -> args.size() == 1 && argExprs.get(0).type().kind() == RuntimeTypeKind.LIST
					? "ARRAY_SORT(" + args.get(0) + ")[CARDINALITY(" + args.get(0) + ")]"
					: "GREATEST(" + String.join(", ", args) + ")";
			default -> throw new UnsupportedFlinkSqlException(
					"Built-in not supported in pure Flink SQL: " + opOpt.get().feelName());
		};
	}

	private String emitInvocation(RuntimeInvocationExpression inv, Map<Integer, String> localBindings) {
		// 1. Statically named builtin invocation (often with named arguments like
		// not(negand: A))
		if (inv.function().isPresent()) {
			String fnName = inv.function().get();
			List<RuntimeExpression> orderedArgs = inv.namedArguments().isEmpty()
					? inv.positionalArguments()
					: orderBuiltinNamedArguments(fnName, inv.namedArguments());
			return emitBuiltinCall(fnName, orderedArgs, localBindings);
		}
		if (inv.target().isEmpty()) {
			throw new UnsupportedFlinkSqlException("Invocation has neither function name nor target");
		}
		RuntimeExpression targetExpr = inv.target().get();
		RuntimeFunctionDefinition fn = resolveTargetFunction(targetExpr);
		if (fn == null || fn.body().isEmpty()) {
			throw new UnsupportedFlinkSqlException("Dynamic invocation target requires hybrid fallback");
		}
		Map<Integer, String> bkmLocals = new HashMap<>(localBindings);
		Map<Integer, RuntimeFunctionDefinition> savedLocalFns = new HashMap<>(localFunctions);
		try {
			if (!inv.namedArguments().isEmpty()) {
				Map<String, RuntimeExpression> byName = new LinkedHashMap<>();
				for (RuntimeNamedArgument na : inv.namedArguments()) {
					byName.put(na.name(), na.expression());
				}
				for (RuntimeFunctionParameter param : fn.parameters()) {
					RuntimeExpression argExpr = byName.get(param.name());
					RuntimeFunctionDefinition fnArg = argExpr != null ? resolveTargetFunction(argExpr) : null;
					if (fnArg != null) {
						localFunctions.put(param.localSlot(), fnArg);
					} else {
						String argSql = argExpr != null
								? emitExpression(argExpr, localBindings)
								: "CAST(NULL AS " + FlinkSqlTypeMapper.toFlinkSqlType(param.type(), options) + ")";
						if (argExpr != null && param.type().kind() == RuntimeTypeKind.ANY
								&& argExpr.type().kind() == RuntimeTypeKind.STRING) {
							argSql = "CAST(" + argSql + " AS STRING)";
						}
						bkmLocals.put(param.localSlot(), "(" + argSql + ")");
					}
				}
			} else {
				if (inv.positionalArguments().size() != fn.parameters().size()) {
					throw new UnsupportedFlinkSqlException("Named/varargs BKM invocation requires hybrid fallback");
				}
				for (int i = 0; i < fn.parameters().size(); i++) {
					RuntimeExpression argExpr = inv.positionalArguments().get(i);
					RuntimeFunctionDefinition fnArg = resolveTargetFunction(argExpr);
					if (fnArg != null) {
						localFunctions.put(fn.parameters().get(i).localSlot(), fnArg);
					} else {
						String argSql = emitExpression(argExpr, localBindings);
						if (fn.parameters().get(i).type().kind() == RuntimeTypeKind.ANY
								&& argExpr.type().kind() == RuntimeTypeKind.STRING) {
							argSql = "CAST(" + argSql + " AS STRING)";
						}
						bkmLocals.put(fn.parameters().get(i).localSlot(), "(" + argSql + ")");
					}
				}
			}
			return emitExpression(fn.body().get(), bkmLocals);
		} finally {
			localFunctions.clear();
			localFunctions.putAll(savedLocalFns);
		}
	}

	private RuntimeFunctionDefinition resolveTargetFunction(RuntimeExpression targetExpr) {
		if (targetExpr instanceof RuntimeFunctionDefinition fn) {
			return fn;
		}
		if (targetExpr instanceof RuntimeLocalReference localRef) {
			return localFunctions.get(localRef.localSlot());
		}
		if (targetExpr instanceof RuntimeValueReference targetRef) {
			RuntimeBkm bkm = bkmBySlot.get(targetRef.sourceSlot());
			if (bkm != null && bkm.functionKind() == RuntimeFunctionKind.FEEL && bkm.function().isPresent()) {
				return bkm.function().get();
			}
		}
		if (targetExpr instanceof RuntimePathExpression path && path.source() instanceof RuntimeValueReference ref) {
			Map<String, RuntimeFunctionDefinition> ctxFns = contextFunctionsBySlot.get(ref.sourceSlot());
			if (ctxFns != null) {
				return ctxFns.get(path.member());
			}
		}
		return null;
	}

	private List<RuntimeExpression> orderBuiltinNamedArguments(String functionName,
			List<RuntimeNamedArgument> namedArguments) {
		Optional<RuntimeBuiltinOperation> opOpt = RuntimeBuiltinOperation.find(functionName);
		if (opOpt.isEmpty()) {
			throw new UnsupportedFlinkSqlException("Unsupported named-arg function: " + functionName);
		}
		Map<String, RuntimeExpression> byName = new LinkedHashMap<>();
		for (RuntimeNamedArgument na : namedArguments) {
			byName.put(na.name().trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " "), na.expression());
		}
		List<String> paramOrder = switch (opOpt.get()) {
			case NOT -> List.of("negand");
			case ABS, FLOOR, CEILING, SQRT, EXP, LOG, EVEN, ODD -> List.of("n", "scale");
			case MODULO -> List.of("dividend", "divisor");
			case DECIMAL -> List.of("n", "scale");
			case ROUND_UP, ROUND_DOWN, ROUND_HALF_UP, ROUND_HALF_DOWN, ROUND_HALF_EVEN -> List.of("n", "scale");
			case STRING_LENGTH, UPPER_CASE, LOWER_CASE -> List.of("string");
			case SUBSTRING -> List.of("string", "start position", "length");
			case SUBSTRING_BEFORE, SUBSTRING_AFTER, CONTAINS, STARTS_WITH, ENDS_WITH -> List.of("string", "match");
			case MATCHES -> List.of("input", "pattern", "flags");
			case REPLACE -> List.of("input", "pattern", "replacement", "flags");
			case SPLIT -> List.of("string", "delimiter");
			case STRING -> List.of("from");
			case NUMBER -> List.of("from", "grouping separator", "decimal separator");
			case DATE -> byName.containsKey("from") ? List.of("from") : List.of("year", "month", "day");
			case DAY_OF_YEAR, DAY_OF_WEEK, WEEK_OF_YEAR, MONTH_OF_YEAR -> List.of("date");
			case COUNT, DISTINCT_VALUES, REVERSE -> List.of("list");
			case LIST_CONTAINS -> List.of("list", "element");
			case SUBLIST -> List.of("list", "start position", "length");
			case STRING_JOIN -> List.of("list", "delimiter", "prefix", "suffix");
			default -> List.of();
		};
		if (paramOrder.isEmpty()) {
			return namedArguments.stream().map(RuntimeNamedArgument::expression).toList();
		}
		List<RuntimeExpression> ordered = new ArrayList<>();
		for (String p : paramOrder) {
			if (byName.containsKey(p)) {
				ordered.add(byName.get(p));
			}
		}
		if (ordered.isEmpty()) {
			throw new UnsupportedFlinkSqlException("Unmapped named arguments for builtin " + functionName);
		}
		return ordered;
	}

	private String emitDecisionTable(RuntimeDecisionTable table, Map<Integer, String> localBindings) {
		List<String> inputExprs = table.inputs().stream().map(in -> emitExpression(in.expression(), localBindings))
				.toList();
		List<String> ruleConditions = new ArrayList<>();
		List<String> ruleOutputs = new ArrayList<>();
		boolean multiOut = table.outputs().size() > 1;
		String rowTypeSql = multiOut ? buildMultiOutputRowType(table.outputs()) : null;

		for (RuntimeDecisionTableRule rule : table.rules()) {
			List<String> preds = new ArrayList<>();
			for (int i = 0; i < inputExprs.size(); i++) {
				RuntimeUnaryTests cell = rule.inputEntries().get(i);
				if (!cell.wildcard()) {
					preds.add(emitUnaryTests(inputExprs.get(i), cell, localBindings));
				}
			}
			String cond = preds.isEmpty() ? "TRUE" : "(" + String.join(" AND ", preds) + ")";
			ruleConditions.add(cond);
			if (multiOut) {
				StringJoiner rowVals = new StringJoiner(", ", "ROW(", ")");
				for (int j = 0; j < table.outputs().size(); j++) {
					rowVals.add(emitExpression(rule.outputEntries().get(j), localBindings));
				}
				ruleOutputs.add("CAST(" + rowVals + " AS " + rowTypeSql + ")");
			} else {
				ruleOutputs.add(emitExpression(rule.outputEntries().get(0), localBindings));
			}
		}

		String defaultSql;
		String elemTypeSql;
		if (multiOut) {
			elemTypeSql = rowTypeSql;
			boolean hasAnyDefault = table.outputs().stream().anyMatch(o -> o.defaultValue().isPresent());
			if (hasAnyDefault) {
				StringJoiner defVals = new StringJoiner(", ", "ROW(", ")");
				for (RuntimeDecisionTableOutput outSpec : table.outputs()) {
					defVals.add(outSpec.defaultValue().map(d -> emitExpression(d, localBindings)).orElse(
							"CAST(NULL AS " + FlinkSqlTypeMapper.toFlinkSqlType(outSpec.type(), options) + ")"));
				}
				defaultSql = "CAST(" + defVals + " AS " + rowTypeSql + ")";
			} else {
				defaultSql = "CAST(NULL AS " + rowTypeSql + ")";
			}
		} else {
			RuntimeDecisionTableOutput outSpec = table.outputs().get(0);
			RuntimeType effectiveType = outSpec.type();
			if (effectiveType.kind() == RuntimeTypeKind.ANY || effectiveType.kind() == RuntimeTypeKind.NULL) {
				for (RuntimeDecisionTableRule rule : table.rules()) {
					RuntimeType rt = rule.outputEntries().get(0).type();
					if (rt.kind() != RuntimeTypeKind.ANY && rt.kind() != RuntimeTypeKind.NULL) {
						effectiveType = rt;
						break;
					}
				}
			}
			elemTypeSql = FlinkSqlTypeMapper.toFlinkSqlType(effectiveType, options);
			defaultSql = outSpec.defaultValue().map(d -> emitExpression(d, localBindings)).orElse(
					(effectiveType.kind() == RuntimeTypeKind.ANY || effectiveType.kind() == RuntimeTypeKind.NULL)
							? "NULL"
							: "CAST(NULL AS " + elemTypeSql + ")");
		}

		return switch (table.hitPolicy()) {
			case UNIQUE, FIRST, ANY -> {
				var rangePlan = SqlRangeTreeOptimizer.analyze(table);
				if (rangePlan.isPresent()) {
					yield SqlRangeTreeOptimizer.emitSqlBinaryTree(rangePlan.get(), inputExprs.get(0), ruleConditions,
							ruleOutputs, defaultSql,
							v -> "CAST(" + v.toPlainString() + " AS " + options.decimalTypeSql() + ")");
				}
				StringBuilder sb = new StringBuilder("(CASE");
				for (int i = 0; i < ruleConditions.size(); i++) {
					sb.append(" WHEN ").append(ruleConditions.get(i)).append(" THEN ").append(ruleOutputs.get(i));
				}
				sb.append(" ELSE ").append(defaultSql).append(" END)");
				yield sb.toString();
			}
			case PRIORITY -> {
				List<Integer> order = priorityRuleOrder(table);
				StringBuilder sb = new StringBuilder("(CASE");
				for (int idx : order) {
					sb.append(" WHEN ").append(ruleConditions.get(idx)).append(" THEN ").append(ruleOutputs.get(idx));
				}
				sb.append(" ELSE ").append(defaultSql).append(" END)");
				yield sb.toString();
			}
			case RULE_ORDER -> emitArrayTable(ruleConditions, ruleOutputs, elemTypeSql);
			case OUTPUT_ORDER -> {
				List<Integer> order = priorityRuleOrder(table);
				List<String> sortedConds = order.stream().map(ruleConditions::get).toList();
				List<String> sortedOuts = order.stream().map(ruleOutputs::get).toList();
				yield emitArrayTable(sortedConds, sortedOuts, elemTypeSql);
			}
			case COLLECT -> emitCollectTable(table.aggregation(), ruleConditions, ruleOutputs, elemTypeSql,
					table.outputs().get(0).type(), defaultSql);
		};
	}

	private String buildMultiOutputRowType(List<RuntimeDecisionTableOutput> outputs) {
		StringJoiner types = new StringJoiner(", ", "ROW<", ">");
		for (int i = 0; i < outputs.size(); i++) {
			RuntimeDecisionTableOutput out = outputs.get(i);
			String colName = out.name().filter(n -> !n.isBlank()).orElse("output_" + i);
			types.add(FlinkSqlTypeMapper.quoteIdentifier(colName) + " "
					+ FlinkSqlTypeMapper.toFlinkSqlType(out.type(), options));
		}
		return types.toString();
	}

	private String emitArrayTable(List<String> conds, List<String> outs, String elemTypeSql) {
		if (conds.isEmpty()) {
			return emptyArraySql(elemTypeSql);
		}
		StringJoiner items = new StringJoiner(", ", "ARRAY[", "]");
		for (int i = 0; i < conds.size(); i++) {
			items.add("CASE WHEN " + conds.get(i) + " THEN " + outs.get(i) + " ELSE CAST(NULL AS " + elemTypeSql
					+ ") END");
		}
		return "ARRAY_REMOVE(" + items + ", CAST(NULL AS " + elemTypeSql + "))";
	}

	private String emitCollectTable(Optional<RuntimeAggregation> agg, List<String> conds, List<String> outs,
			String elemTypeSql, RuntimeType outType, String defaultSql) {
		if (agg.isEmpty()) {
			return emitArrayTable(conds, outs, elemTypeSql);
		}
		if (conds.isEmpty()) {
			return defaultSql;
		}
		return switch (agg.get()) {
			case SUM -> {
				StringJoiner terms = new StringJoiner(" + ", "(", ")");
				for (int i = 0; i < conds.size(); i++) {
					terms.add("CASE WHEN " + conds.get(i) + " THEN CAST(" + outs.get(i) + " AS "
							+ options.decimalTypeSql() + ") ELSE CAST(0 AS " + options.decimalTypeSql() + ") END");
				}
				String anyMatch = String.join(" OR ", conds);
				yield "(CASE WHEN (" + anyMatch + ") THEN CAST(" + terms + " AS " + options.decimalTypeSql()
						+ ") ELSE CAST(" + defaultSql + " AS " + options.decimalTypeSql() + ") END)";
			}
			case COUNT -> {
				StringJoiner terms = new StringJoiner(" + ", "(", ")");
				for (String cond : conds) {
					terms.add("CASE WHEN " + cond + " THEN CAST(1 AS " + options.decimalTypeSql() + ") ELSE CAST(0 AS "
							+ options.decimalTypeSql() + ") END");
				}
				yield terms.toString();
			}
			case MIN -> {
				String arr = emitArrayTable(conds, outs, elemTypeSql);
				yield "(CASE WHEN CARDINALITY(" + arr + ") = 0 THEN " + defaultSql + " ELSE ARRAY_SORT(" + arr
						+ ")[1] END)";
			}
			case MAX -> {
				String arr = emitArrayTable(conds, outs, elemTypeSql);
				yield "(CASE WHEN CARDINALITY(" + arr + ") = 0 THEN " + defaultSql + " ELSE ARRAY_SORT(" + arr
						+ ")[CARDINALITY(" + arr + ")] END)";
			}
		};
	}

	private String emitUnaryTests(String inputSql, RuntimeUnaryTests tests, Map<Integer, String> localBindings) {
		if (tests.wildcard()) {
			return "TRUE";
		}
		List<String> parts = new ArrayList<>();
		for (RuntimeUnaryTest t : tests.tests()) {
			if (t instanceof RuntimeComparisonUnaryTest cmp) {
				String ep = emitExpression(cmp.endpoint(), localBindings);
				String op = switch (cmp.operator()) {
					case EQUAL -> "=";
					case NOT_EQUAL -> "<>";
					case LESS -> "<";
					case LESS_EQUAL -> "<=";
					case GREATER -> ">";
					case GREATER_EQUAL -> ">=";
				};
				parts.add("((" + inputSql + ") " + op + " (" + ep + "))");
			} else if (t instanceof RuntimeRangeUnaryTest rng) {
				RuntimeRangeExpression r = rng.range();
				List<String> bounds = new ArrayList<>();
				if (r.lower().isPresent()) {
					String lo = emitExpression(r.lower().get(), localBindings);
					String op = r.lowerBoundary() == RuntimeRangeBoundary.CLOSED ? ">=" : ">";
					bounds.add("((" + inputSql + ") " + op + " (" + lo + "))");
				}
				if (r.upper().isPresent()) {
					String hi = emitExpression(r.upper().get(), localBindings);
					String op = r.upperBoundary() == RuntimeRangeBoundary.CLOSED ? "<=" : "<";
					bounds.add("((" + inputSql + ") " + op + " (" + hi + "))");
				}
				parts.add("(" + String.join(" AND ", bounds) + ")");
			} else if (t instanceof RuntimeExpressionUnaryTest exprTest) {
				String e = emitExpression(exprTest.expression(), localBindings);
				if (exprTest.expression().type().kind() == RuntimeTypeKind.LIST) {
					parts.add("ARRAY_CONTAINS(" + e + ", " + inputSql + ")");
				} else {
					parts.add("((" + inputSql + ") = (" + e + "))");
				}
			} else {
				throw new UnsupportedFlinkSqlException("Unsupported unary test: " + t.getClass().getSimpleName());
			}
		}
		String disjunction = "(" + String.join(" OR ", parts) + ")";
		return tests.negated() ? "(NOT " + disjunction + ")" : disjunction;
	}

	private static RuntimeType inferListElementType(RuntimeExpression expr) {
		if (expr instanceof RuntimeListExpression listExpr && !listExpr.elements().isEmpty()) {
			RuntimeType t = inferExprType(listExpr.elements().get(0));
			if (t != null && t.kind() != RuntimeTypeKind.ANY && t.kind() != RuntimeTypeKind.NULL) {
				return t;
			}
		}
		if (expr instanceof RuntimeConditionalExpression cond) {
			RuntimeType t = inferListElementType(cond.thenExpression());
			return t != null ? t : inferListElementType(cond.elseExpression());
		}
		if (expr.type() != null && expr.type().kind() == RuntimeTypeKind.LIST && expr.type().elementType() != null
				&& expr.type().elementType().kind() != RuntimeTypeKind.ANY
				&& expr.type().elementType().kind() != RuntimeTypeKind.NULL) {
			return expr.type().elementType();
		}
		return null;
	}

	private static String unwrapScalar(RuntimeExpression expr, String sql) {
		if (expr.type() != null && expr.type().kind() == RuntimeTypeKind.LIST) {
			return "(" + sql + ")[1]";
		}
		return sql;
	}

	private static boolean looksLikeStringSql(String sql) {
		String s = sql.trim();
		while (s.startsWith("(") && s.endsWith(")") && s.length() > 2) {
			s = s.substring(1, s.length() - 1).trim();
		}
		return s.startsWith("'") || s.startsWith("CONCAT(") || s.startsWith("UPPER(") || s.startsWith("LOWER(")
				|| s.startsWith("SUBSTRING(") || s.endsWith("AS STRING)") || s.contains(" AS STRING)");
	}

	private static RuntimeType inferExprType(RuntimeExpression expr) {
		if (expr.type() != null && expr.type().kind() != RuntimeTypeKind.ANY
				&& expr.type().kind() != RuntimeTypeKind.NULL) {
			return expr.type();
		}
		if (expr instanceof RuntimeBinaryExpression bin) {
			return switch (bin.operator()) {
				case EQUAL, NOT_EQUAL, LESS, LESS_EQUAL, GREATER, GREATER_EQUAL, AND, OR ->
					RuntimeType.scalar(RuntimeTypeKind.BOOLEAN);
				case SUBTRACT, MULTIPLY, DIVIDE, POWER -> RuntimeType.scalar(RuntimeTypeKind.NUMBER);
				case ADD -> (bin.left().type().kind() == RuntimeTypeKind.STRING
						|| bin.right().type().kind() == RuntimeTypeKind.STRING)
								? RuntimeType.scalar(RuntimeTypeKind.STRING)
								: RuntimeType.scalar(RuntimeTypeKind.NUMBER);
			};
		}
		if (expr instanceof RuntimeUnaryExpression u) {
			return u.operator() == RuntimeUnaryOperator.NOT
					? RuntimeType.scalar(RuntimeTypeKind.BOOLEAN)
					: RuntimeType.scalar(RuntimeTypeKind.NUMBER);
		}
		if (expr instanceof RuntimeBetweenExpression || expr instanceof RuntimeInExpression
				|| expr instanceof RuntimeQuantifiedExpression) {
			return RuntimeType.scalar(RuntimeTypeKind.BOOLEAN);
		}
		return expr.type();
	}

	private static String emptyArraySql(String elemTypeSql) {
		return "ARRAY_REMOVE(ARRAY[CAST(NULL AS " + elemTypeSql + ")], CAST(NULL AS " + elemTypeSql + "))";
	}

	private static String throwUnsupported(String detail) {
		throw new UnsupportedFlinkSqlException("Unsupported in pure Flink SQL: " + detail);
	}

	private String emitFilter(RuntimeFilterExpression filter, Map<Integer, String> localBindings) {
		String srcSql = emitExpression(filter.source(), localBindings);
		if (filter.filter().type().kind() == RuntimeTypeKind.NUMBER) {
			String idxSql = emitExpression(filter.filter(), localBindings);
			String elemTypeSql = FlinkSqlTypeMapper.toFlinkSqlType(filter.type(), options);
			return "(CASE WHEN CAST(" + idxSql + " AS INT) > 0 AND CAST(" + idxSql + " AS INT) <= CARDINALITY(" + srcSql
					+ ") THEN (" + srcSql + ")[CAST(" + idxSql + " AS INT)] WHEN CAST(" + idxSql
					+ " AS INT) < 0 AND (CARDINALITY(" + srcSql + ") + CAST(" + idxSql + " AS INT) + 1) >= 1 THEN ("
					+ srcSql + ")[CARDINALITY(" + srcSql + ") + CAST(" + idxSql + " AS INT) + 1] ELSE CAST(NULL AS "
					+ elemTypeSql + ") END)";
		}
		Map<Integer, String> filterLocals = new HashMap<>(localBindings);
		RuntimeType elemType = filter.source().type().elementType();
		UnnestBinding ub = buildUnnestBinding(srcSql, elemType, "_ft_" + filter.localSlot(),
				"_fe_" + filter.localSlot());
		filterLocals.put(filter.localSlot(), ub.elementSql());
		String predSql = emitExpression(filter.filter(), filterLocals);
		RuntimeType outElemType = filter.source().type().elementType();
		if (outElemType == null || outElemType.kind() == RuntimeTypeKind.ANY
				|| outElemType.kind() == RuntimeTypeKind.NULL) {
			outElemType = filter.type().elementType() != null
					? filter.type().elementType()
					: RuntimeType.scalar(RuntimeTypeKind.STRING);
		}
		String emptySql = emptyArraySql(FlinkSqlTypeMapper.toFlinkSqlType(outElemType, options));
		String aggExpr = "COALESCE(ARRAY_AGG(" + ub.elementSql() + "), " + emptySql + ")";
		return registerUnnest(ub.fromClause(), aggExpr, "(" + predSql + ")");
	}

	private record UnnestBinding(String fromClause, String elementSql) {
	}

	private UnnestBinding buildUnnestBinding(String arraySql, RuntimeType elemType, String tableAlias,
			String scalarAlias) {
		if (elemType != null && elemType.kind() == RuntimeTypeKind.CONTEXT && !elemType.fieldLayout().isEmpty()) {
			StringJoiner cols = new StringJoiner(", ");
			StringJoiner rowArgs = new StringJoiner(", ", "ROW(", ")");
			for (RuntimeField f : elemType.fieldLayout()) {
				String q = FlinkSqlTypeMapper.quoteIdentifier(f.name());
				cols.add(q);
				rowArgs.add(tableAlias + "." + q);
			}
			String fromClause = "UNNEST(" + arraySql + ") AS " + tableAlias + "(" + cols + ")";
			String elemSql = "CAST(" + rowArgs + " AS " + FlinkSqlTypeMapper.toFlinkSqlType(elemType, options) + ")";
			return new UnnestBinding(fromClause, elemSql);
		}
		return new UnnestBinding("UNNEST(" + arraySql + ") AS " + tableAlias + "(" + scalarAlias + ")", scalarAlias);
	}

	private String emitQuantified(RuntimeQuantifiedExpression quant, Map<Integer, String> localBindings) {
		if (quant.bindings().size() != 1) {
			throw new UnsupportedFlinkSqlException("Multi-binding quantified expression requires hybrid fallback");
		}
		RuntimeQuantifiedBinding b = quant.bindings().get(0);
		String srcSql = emitExpression(b.source(), localBindings);
		Map<Integer, String> qLocals = new HashMap<>(localBindings);
		UnnestBinding ub = buildUnnestBinding(srcSql, b.source().type().elementType(), "_qt_" + b.localSlot(),
				"_qe_" + b.localSlot());
		qLocals.put(b.localSlot(), ub.elementSql());
		String satSql = emitExpression(quant.satisfies(), qLocals);
		if (quant.quantifier() == RuntimeQuantifier.SOME) {
			return registerUnnest(ub.fromClause(),
					"(COALESCE(MAX(CASE WHEN (" + satSql + ") THEN 1 ELSE 0 END), 0) = 1)", null);
		}
		return registerUnnest(ub.fromClause(), "(COALESCE(MIN(CASE WHEN (" + satSql + ") THEN 1 ELSE 0 END), 1) = 1)",
				null);
	}

	private String emitFor(RuntimeForExpression forExpr, Map<Integer, String> localBindings) {
		RuntimeType elemType = forExpr.type().elementType();
		if (elemType == null || elemType.kind() == RuntimeTypeKind.ANY || elemType.kind() == RuntimeTypeKind.NULL) {
			elemType = inferExprType(forExpr.result());
		}
		if (elemType == null) {
			elemType = RuntimeType.scalar(RuntimeTypeKind.ANY);
		}
		String emptySql = (elemType.kind() == RuntimeTypeKind.ANY || elemType.kind() == RuntimeTypeKind.NULL)
				? null
				: emptyArraySql(FlinkSqlTypeMapper.toFlinkSqlType(elemType, options));
		if (forExpr.iterations().size() > 1) {
			Map<Integer, String> iterLocals = new HashMap<>(localBindings);
			StringJoiner fromClause = new StringJoiner(" LEFT JOIN ");
			for (int i = 0; i < forExpr.iterations().size(); i++) {
				RuntimeIteration it = forExpr.iterations().get(i);
				String srcSql = emitIterationSourceAsArray(it, iterLocals);
				String elemAlias = "_it_" + it.localSlot();
				iterLocals.put(it.localSlot(), elemAlias);
				fromClause.add("UNNEST(" + srcSql + ") AS _fort_" + i + "(" + elemAlias + ") ON TRUE");
			}
			String bodySql = emitExpression(forExpr.result(), iterLocals);
			String aggExpr = (elemType.kind() == RuntimeTypeKind.ANY || elemType.kind() == RuntimeTypeKind.NULL)
					? "ARRAY_AGG(" + bodySql + ")"
					: "COALESCE(ARRAY_AGG(" + bodySql + "), " + emptySql + ")";
			return registerUnnest(fromClause.toString(), aggExpr, null);
		}
		RuntimeIteration it = forExpr.iterations().get(0);
		// ARRAY_AGG over UNNEST has no ordering guarantee. Emit bounded literal
		// iterations directly, as for constant ranges, retaining duplicates and nulls.
		if (it.end().isEmpty() && it.source() instanceof RuntimeListExpression list && !list.elements().isEmpty()
				&& list.elements().size() <= 64) {
			StringJoiner elems = new StringJoiner(", ", "ARRAY[", "]");
			for (RuntimeExpression element : list.elements()) {
				Map<Integer, String> iterLocals = new HashMap<>(localBindings);
				iterLocals.put(it.localSlot(), emitExpression(element, localBindings));
				elems.add(emitExpression(forExpr.result(), iterLocals));
			}
			return elems.toString();
		}
		if (it.end().isPresent()) {
			if (it.source() instanceof RuntimeConstant startC && it.end().get() instanceof RuntimeConstant endC
					&& startC.kind() == RuntimeConstantKind.NUMBER && endC.kind() == RuntimeConstantKind.NUMBER) {
				int start = new java.math.BigDecimal(startC.value()).intValueExact();
				int end = new java.math.BigDecimal(endC.value()).intValueExact();
				int step = start <= end ? 1 : -1;
				int count = Math.abs(end - start) + 1;
				if (count <= 64) {
					StringJoiner elems = new StringJoiner(", ", "ARRAY[", "]");
					for (int i = 0; i < count; i++) {
						int val = start + i * step;
						Map<Integer, String> iterLocals = new HashMap<>(localBindings);
						iterLocals.put(it.localSlot(), "CAST(" + val + " AS " + options.decimalTypeSql() + ")");
						elems.add(emitExpression(forExpr.result(), iterLocals));
					}
					return elems.toString();
				}
			}
			throw new UnsupportedFlinkSqlException("Dynamic range for-loop requires hybrid fallback");
		}
		String srcSql = emitExpression(it.source(), localBindings);
		Map<Integer, String> iterLocals = new HashMap<>(localBindings);
		UnnestBinding ub = buildUnnestBinding(srcSql, it.source().type().elementType(), "_fort_" + it.localSlot(),
				"_it_" + it.localSlot());
		iterLocals.put(it.localSlot(), ub.elementSql());
		String bodySql = emitExpression(forExpr.result(), iterLocals);
		String aggExpr = (elemType.kind() == RuntimeTypeKind.ANY || elemType.kind() == RuntimeTypeKind.NULL)
				? "ARRAY_AGG(" + bodySql + ")"
				: "COALESCE(ARRAY_AGG(" + bodySql + "), " + emptySql + ")";
		return registerUnnest(ub.fromClause(), aggExpr, null);
	}

	private String emitIterationSourceAsArray(RuntimeIteration it, Map<Integer, String> localBindings) {
		if (it.end().isPresent()) {
			if (it.source() instanceof RuntimeConstant startC && it.end().get() instanceof RuntimeConstant endC
					&& startC.kind() == RuntimeConstantKind.NUMBER && endC.kind() == RuntimeConstantKind.NUMBER) {
				int start = new java.math.BigDecimal(startC.value()).intValueExact();
				int end = new java.math.BigDecimal(endC.value()).intValueExact();
				int step = start <= end ? 1 : -1;
				int count = Math.abs(end - start) + 1;
				if (count <= 64) {
					StringJoiner elems = new StringJoiner(", ", "ARRAY[", "]");
					for (int i = 0; i < count; i++) {
						elems.add("CAST(" + (start + i * step) + " AS " + options.decimalTypeSql() + ")");
					}
					return elems.toString();
				}
			}
			throw new UnsupportedFlinkSqlException("Dynamic range for-loop requires hybrid fallback");
		}
		return emitExpression(it.source(), localBindings);
	}

	private String emitIndexOf(String listSql, String matchSql) {
		String decType = options.decimalTypeSql();
		String col = "__dmn_un_" + (++unnestSeq);
		String colQuoted = FlinkSqlTypeMapper.quoteIdentifier(col);
		StringJoiner indices = new StringJoiner(", ", "ARRAY[", "]");
		for (int i = 1; i <= 64; i++) {
			indices.add(Integer.toString(i));
		}
		String subquery = "SELECT `__dmn_row_id`, ARRAY_SORT(ARRAY_AGG(CAST(_idx_pos AS " + decType + "))) AS "
				+ colQuoted + " FROM {prevCte} LEFT JOIN UNNEST(" + indices + ") AS _idx_t(_idx_pos) ON TRUE"
				+ " WHERE _idx_pos <= CARDINALITY(" + listSql + ") AND ((" + listSql + ")[_idx_pos] = (" + matchSql
				+ ")) GROUP BY `__dmn_row_id`";
		pendingUnnests.add(new UnnestStep(col, "", "", null, subquery));
		return "(CASE WHEN (" + listSql + ") IS NULL THEN CAST(NULL AS ARRAY<" + decType + ">) ELSE COALESCE("
				+ colQuoted + ", " + emptyArraySql(decType) + ") END)";
	}

	private String emitTimeBuiltin(List<String> args) {
		if (args.size() == 1) {
			String s = "CAST(" + args.get(0) + " AS STRING)";
			return "(CASE WHEN POSITION('T' IN " + s + ") > 0 THEN SUBSTRING(" + s + ", POSITION('T' IN " + s
					+ ") + 1) ELSE " + s + " END)";
		}
		if (args.size() == 3 || args.size() == 4) {
			String hh = "LPAD(CAST(CAST(" + args.get(0) + " AS INT) AS STRING), 2, '0')";
			String mm = "LPAD(CAST(CAST(" + args.get(1) + " AS INT) AS STRING), 2, '0')";
			String s = args.get(2);
			String sd = "CAST(" + s + " AS DOUBLE)";
			String ss = "(CASE WHEN (" + sd + ") = FLOOR(" + sd + ") THEN LPAD(CAST(CAST(FLOOR(" + sd
					+ ") AS INT) AS STRING), 2, '0') ELSE CONCAT(LPAD(CAST(CAST(FLOOR(" + sd
					+ ") AS INT) AS STRING), 2, '0'), '.', LPAD(CAST(CAST(ROUND((" + sd + " - FLOOR(" + sd
					+ ")) * 1000) AS INT) AS STRING), 3, '0')) END)";
			if (args.size() == 3) {
				return "CONCAT(" + hh + ", ':', " + mm + ", ':', " + ss + ")";
			}
			String tz = args.get(3);
			String off = "(CASE WHEN (" + tz + ") IS NULL THEN '' ELSE CONCAT(CASE WHEN (" + tz
					+ ") < 0 THEN '-' ELSE '+' END, LPAD(CAST(CAST(FLOOR(ABS(" + tz
					+ ") / 3600) AS INT) AS STRING), 2, '0'), ':', LPAD(CAST(CAST(MOD(CAST(FLOOR(ABS(" + tz
					+ ") / 60) AS BIGINT), 60) AS INT) AS STRING), 2, '0')) END)";
			return "CONCAT(" + hh + ", ':', " + mm + ", ':', " + ss + ", " + off + ")";
		}
		return throwUnsupported("time() arity " + args.size());
	}

	private String emitIsoOffsetSeconds(String dtSql) {
		String decType = options.decimalTypeSql();
		String tail = "SUBSTRING(CAST(" + dtSql + " AS STRING), 20)";
		String sign = "CASE WHEN REGEXP_EXTRACT(" + tail
				+ ", '([+-])([0-9]{2}):([0-9]{2})', 1) = '-' THEN -1 ELSE 1 END";
		String hh = "TRY_CAST(REGEXP_EXTRACT(" + tail + ", '([+-])([0-9]{2}):([0-9]{2})', 2) AS BIGINT)";
		String mm = "TRY_CAST(REGEXP_EXTRACT(" + tail + ", '([+-])([0-9]{2}):([0-9]{2})', 3) AS BIGINT)";
		return "(CASE WHEN " + tail + " = 'Z' THEN CAST(0 AS " + decType + ") WHEN " + hh + " IS NOT NULL THEN CAST(("
				+ sign + ") * ((" + hh + ") * 3600 + (" + mm + ") * 60) AS " + decType + ") ELSE CAST(NULL AS "
				+ decType + ") END)";
	}

	private String emitIsoEpochSeconds(String dtSql) {
		String localEpoch = "UNIX_TIMESTAMP(REPLACE(SUBSTRING(CAST(" + dtSql
				+ " AS STRING), 1, 19), 'T', ' '), 'yyyy-MM-dd HH:mm:ss')";
		String offset = "COALESCE(CAST(" + emitIsoOffsetSeconds(dtSql) + " AS BIGINT), CAST(0 AS BIGINT))";
		return "((" + localEpoch + ") - (" + offset + "))";
	}

	private String emitParseIsoDurationSeconds(String strSql) {
		String decType = options.decimalTypeSql();
		String s = "CAST(" + strSql + " AS STRING)";
		String sign = "(CASE WHEN LEFT(" + s + ", 1) = '-' THEN CAST(-1 AS " + decType + ") ELSE CAST(1 AS " + decType
				+ ") END)";
		String days = "COALESCE(TRY_CAST(REGEXP_EXTRACT(" + s + ", '([0-9]+)D', 1) AS " + decType + "), CAST(0 AS "
				+ decType + "))";
		String hours = "COALESCE(TRY_CAST(REGEXP_EXTRACT(" + s + ", 'T.*?([0-9]+)H', 1) AS " + decType + "), CAST(0 AS "
				+ decType + "))";
		String mins = "COALESCE(TRY_CAST(REGEXP_EXTRACT(" + s + ", 'T.*?([0-9]+)M', 1) AS " + decType + "), CAST(0 AS "
				+ decType + "))";
		String secs = "COALESCE(TRY_CAST(REGEXP_EXTRACT(" + s + ", 'T.*?([0-9]+(?:\\.[0-9]+)?)S', 1) AS " + decType
				+ "), CAST(0 AS " + decType + "))";
		return "(CASE WHEN " + s + " IS NULL THEN CAST(NULL AS " + decType + ") ELSE ((" + sign + ") * ((" + days
				+ ") * 86400 + (" + hours + ") * 3600 + (" + mins + ") * 60 + (" + secs + "))) END)";
	}

	private String emitYearsAndMonthsDuration(String fromSql, String toSql) {
		String decType = options.decimalTypeSql();
		String d1 = "CAST(SUBSTRING(CAST(" + fromSql + " AS STRING), 1, 10) AS DATE)";
		String d2 = "CAST(SUBSTRING(CAST(" + toSql + " AS STRING), 1, 10) AS DATE)";
		String raw = "((EXTRACT(YEAR FROM " + d2 + ") - EXTRACT(YEAR FROM " + d1 + ")) * 12 + (EXTRACT(MONTH FROM " + d2
				+ ") - EXTRACT(MONTH FROM " + d1 + ")))";
		return "CAST((CASE WHEN " + raw + " > 0 AND EXTRACT(DAY FROM " + d2 + ") < EXTRACT(DAY FROM " + d1 + ") THEN "
				+ raw + " - 1 WHEN " + raw + " < 0 AND EXTRACT(DAY FROM " + d2 + ") > EXTRACT(DAY FROM " + d1
				+ ") THEN " + raw + " + 1 ELSE " + raw + " END) AS " + decType + ")";
	}

	private String emitTemporalDurationArithmetic(String temporalSql, String isoDuration, boolean negate) {
		int sign = negate ? -1 : 1;
		try {
			java.time.Period p = java.time.Period.parse(isoDuration);
			String cur = temporalSql;
			if (p.getYears() != 0) {
				cur = "TIMESTAMPADD(YEAR, " + (sign * p.getYears()) + ", " + cur + ")";
			}
			if (p.getMonths() != 0) {
				cur = "TIMESTAMPADD(MONTH, " + (sign * p.getMonths()) + ", " + cur + ")";
			}
			if (p.getDays() != 0) {
				cur = "TIMESTAMPADD(DAY, " + (sign * p.getDays()) + ", " + cur + ")";
			}
			return cur;
		} catch (java.time.format.DateTimeParseException ignored) {
		}
		try {
			java.time.Duration d = java.time.Duration.parse(isoDuration);
			long secs = sign * d.getSeconds();
			return "TIMESTAMPADD(SECOND, " + secs + ", " + temporalSql + ")";
		} catch (java.time.format.DateTimeParseException ignored) {
		}
		throw new UnsupportedFlinkSqlException("Duration literal requires hybrid fallback");
	}

	private String emitListContains(RuntimeExpression listExpr, RuntimeExpression elemExpr, String listSql,
			String elemSql) {
		RuntimeType listElemType = listExpr.type().elementType();
		RuntimeType targetType = elemExpr.type();
		if (listElemType != null && listElemType.kind() != RuntimeTypeKind.ANY
				&& targetType.kind() != RuntimeTypeKind.ANY && targetType.kind() != RuntimeTypeKind.NULL
				&& listElemType.kind() != targetType.kind()) {
			return "(CASE WHEN (" + listSql + ") IS NULL THEN CAST(NULL AS BOOLEAN) ELSE FALSE END)";
		}
		return "ARRAY_CONTAINS(" + listSql + ", " + elemSql + ")";
	}

	private String emitRemove(String listSql, String posSql) {
		String p = "CAST(" + posSql + " AS INT)";
		String eff = "(CASE WHEN " + p + " < 0 THEN CARDINALITY(" + listSql + ") + " + p + " + 1 ELSE " + p + " END)";
		return "(CASE WHEN " + eff + " < 1 OR " + eff + " > CARDINALITY(" + listSql + ") THEN " + listSql + " WHEN "
				+ eff + " = 1 THEN COALESCE(ARRAY_SLICE(" + listSql + ", 2), ARRAY_SLICE(" + listSql + ", 1, 0)) WHEN "
				+ eff + " = CARDINALITY(" + listSql + ") THEN ARRAY_SLICE(" + listSql + ", 1, " + eff
				+ " - 1) ELSE ARRAY_CONCAT(ARRAY_SLICE(" + listSql + ", 1, " + eff + " - 1), ARRAY_SLICE(" + listSql
				+ ", " + eff + " + 1)) END)";
	}

	private String emitInsertBefore(String listSql, String posSql, String itemSql) {
		String p = "CAST(" + posSql + " AS INT)";
		String eff = "(CASE WHEN " + p + " < 0 THEN CARDINALITY(" + listSql + ") + " + p + " + 1 ELSE " + p + " END)";
		return "(CASE WHEN " + eff + " = 1 THEN ARRAY_CONCAT(ARRAY[" + itemSql + "], " + listSql
				+ ") ELSE ARRAY_CONCAT(ARRAY_SLICE(" + listSql + ", 1, " + eff + " - 1), ARRAY[" + itemSql
				+ "], ARRAY_SLICE(" + listSql + ", " + eff + ")) END)";
	}

	private String emitReplace(List<RuntimeExpression> argExprs, List<String> args) {
		if (args.size() != 3) {
			return throwUnsupported("replace() with flags");
		}
		// Flink REGEXP_REPLACE treats '$0' literally instead of expanding the full
		// match backreference. For literal character-class patterns like "[aeiouy]"
		// with a '$0' replacement template, expand into exact nested SQL REPLACE calls.
		if (argExprs.get(1) instanceof RuntimeConstant patConst && patConst.kind() == RuntimeConstantKind.STRING
				&& argExprs.get(2) instanceof RuntimeConstant repConst
				&& repConst.kind() == RuntimeConstantKind.STRING) {
			String pat = patConst.value();
			String rep = repConst.value();
			if (rep.contains("$0") && pat.length() >= 3 && pat.startsWith("[") && pat.endsWith("]")
					&& !pat.contains("-") && !pat.contains("^") && !pat.contains("\\")) {
				String chars = pat.substring(1, pat.length() - 1);
				String wrapperChars = rep.replace("$0", "");
				boolean safe = true;
				for (int i = 0; i < wrapperChars.length(); i++) {
					if (chars.indexOf(wrapperChars.charAt(i)) >= 0) {
						safe = false;
						break;
					}
				}
				if (safe) {
					String cur = args.get(0);
					for (int i = 0; i < chars.length(); i++) {
						String ch = String.valueOf(chars.charAt(i));
						String targetRep = rep.replace("$0", ch);
						cur = "REPLACE(" + cur + ", " + FlinkSqlTypeMapper.quoteStringLiteral(ch) + ", "
								+ FlinkSqlTypeMapper.quoteStringLiteral(targetRep) + ")";
					}
					return cur;
				}
			}
		}
		return "REGEXP_REPLACE(" + args.get(0) + ", " + args.get(1) + ", " + args.get(2) + ")";
	}

	private String emitFlatten(RuntimeExpression argExpr, String argSql, Map<Integer, String> localBindings) {
		if (argExpr instanceof RuntimeListExpression listExpr) {
			List<String> parts = new ArrayList<>();
			for (RuntimeExpression elem : listExpr.elements()) {
				if (elem.type().kind() == RuntimeTypeKind.LIST || inferListElementType(elem) != null) {
					parts.add(emitFlatten(elem, emitExpression(elem, localBindings), localBindings));
				} else {
					parts.add("ARRAY[" + emitExpression(elem, localBindings) + "]");
				}
			}
			if (parts.isEmpty()) {
				return argSql;
			}
			return parts.size() == 1 ? parts.get(0) : "ARRAY_CONCAT(" + String.join(", ", parts) + ")";
		}
		List<RuntimeExpression> appendArgs = extractAppendArgs(argExpr);
		if (appendArgs != null && !appendArgs.isEmpty()) {
			List<String> parts = new ArrayList<>();
			for (RuntimeExpression elem : appendArgs) {
				if (elem.type().kind() == RuntimeTypeKind.LIST || inferListElementType(elem) != null) {
					parts.add(emitFlatten(elem, emitExpression(elem, localBindings), localBindings));
				} else {
					parts.add("ARRAY[" + emitExpression(elem, localBindings) + "]");
				}
			}
			return parts.size() == 1 ? parts.get(0) : "ARRAY_CONCAT(" + String.join(", ", parts) + ")";
		}
		if (argExpr.type().kind() == RuntimeTypeKind.LIST && argExpr.type().elementType() != null
				&& argExpr.type().elementType().kind() == RuntimeTypeKind.LIST) {
			RuntimeType innerElem = argExpr.type().elementType().elementType();
			String innerTypeSql = FlinkSqlTypeMapper.toFlinkSqlType(
					innerElem != null ? innerElem : RuntimeType.scalar(RuntimeTypeKind.STRING), options);
			String fromClause = "UNNEST(" + argSql
					+ ") AS _fl_t1(_fl_out) ON TRUE LEFT JOIN UNNEST(_fl_out) AS _fl_t2(_fl_in) ON TRUE";
			return registerUnnest(fromClause, "COALESCE(ARRAY_AGG(_fl_in), " + emptyArraySql(innerTypeSql) + ")", null);
		}
		return argSql;
	}

	private String emitSum(List<RuntimeExpression> argExprs, List<String> args, Map<Integer, String> localBindings) {
		if (args.size() > 1) {
			return "(" + String.join(" + ", args) + ")";
		}
		if (argExprs.get(0) instanceof RuntimeListExpression listExpr && !listExpr.elements().isEmpty()) {
			return "(" + String.join(" + ",
					listExpr.elements().stream().map(e -> emitExpression(e, localBindings)).toList()) + ")";
		}
		String algebraic = tryEmitAlgebraicSum(argExprs.get(0), localBindings);
		if (algebraic != null) {
			return algebraic;
		}
		return registerUnnest("UNNEST(" + args.get(0) + ") AS _st(_se)", "SUM(_se)", null);
	}

	private String tryEmitAlgebraicSum(RuntimeExpression expr, Map<Integer, String> localBindings) {
		List<RuntimeExpression> concatArgs = extractConcatenateArgs(expr);
		if (concatArgs == null || concatArgs.isEmpty()) {
			return null;
		}
		List<RuntimeExpression> flatParts = new ArrayList<>();
		flattenConcatenateParts(concatArgs, flatParts);
		String decType = options.decimalTypeSql();
		List<String> terms = new ArrayList<>();
		List<String> nonEmptyConds = new ArrayList<>();
		for (RuntimeExpression part : flatParts) {
			if (part instanceof RuntimeConditionalExpression cond) {
				if (cond.thenExpression() instanceof RuntimeListExpression thenList && thenList.elements().size() == 1
						&& cond.elseExpression() instanceof RuntimeListExpression elseList
						&& elseList.elements().isEmpty()) {
					String c = emitExpression(cond.condition(), localBindings);
					String v = emitExpression(thenList.elements().get(0), localBindings);
					terms.add("(CASE WHEN (" + c + ") THEN CAST(" + v + " AS " + decType + ") ELSE CAST(0 AS " + decType
							+ ") END)");
					nonEmptyConds.add("(" + c + ")");
					continue;
				}
				if (cond.elseExpression() instanceof RuntimeListExpression elseList && elseList.elements().size() == 1
						&& cond.thenExpression() instanceof RuntimeListExpression thenList
						&& thenList.elements().isEmpty()) {
					String c = emitExpression(cond.condition(), localBindings);
					String v = emitExpression(elseList.elements().get(0), localBindings);
					terms.add("(CASE WHEN (" + c + ") THEN CAST(0 AS " + decType + ") ELSE CAST(" + v + " AS " + decType
							+ ") END)");
					nonEmptyConds.add("(NOT (" + c + "))");
					continue;
				}
			}
			if (part instanceof RuntimeListExpression listExpr) {
				if (listExpr.elements().isEmpty()) {
					continue;
				}
				for (RuntimeExpression e : listExpr.elements()) {
					terms.add("CAST(" + emitExpression(e, localBindings) + " AS " + decType + ")");
				}
				nonEmptyConds.add("TRUE");
				continue;
			}
			return null;
		}
		if (terms.isEmpty()) {
			return "CAST(NULL AS " + decType + ")";
		}
		String sumExpr = "(" + String.join(" + ", terms) + ")";
		if (nonEmptyConds.contains("TRUE")) {
			return sumExpr;
		}
		return "(CASE WHEN (" + String.join(" OR ", nonEmptyConds) + ") THEN " + sumExpr + " ELSE CAST(NULL AS "
				+ decType + ") END)";
	}

	private static void flattenConcatenateParts(List<RuntimeExpression> args, List<RuntimeExpression> out) {
		for (RuntimeExpression a : args) {
			List<RuntimeExpression> nested = extractConcatenateArgs(a);
			if (nested != null) {
				flattenConcatenateParts(nested, out);
			} else {
				out.add(a);
			}
		}
	}

	private static List<RuntimeExpression> extractAppendArgs(RuntimeExpression expr) {
		if (expr instanceof RuntimeFunctionCall call
				&& RuntimeBuiltinOperation.find(call.function()).orElse(null) == RuntimeBuiltinOperation.APPEND) {
			return call.arguments();
		}
		if (expr instanceof RuntimeInvocationExpression inv && inv.function().isPresent()
				&& RuntimeBuiltinOperation.find(inv.function().get()).orElse(null) == RuntimeBuiltinOperation.APPEND
				&& inv.namedArguments().isEmpty()) {
			return inv.positionalArguments();
		}
		return null;
	}

	private static List<RuntimeExpression> extractConcatenateArgs(RuntimeExpression expr) {
		if (expr instanceof RuntimeFunctionCall call) {
			RuntimeBuiltinOperation op = RuntimeBuiltinOperation.find(call.function()).orElse(null);
			if (op == RuntimeBuiltinOperation.CONCATENATE) {
				return call.arguments();
			}
			if (op == RuntimeBuiltinOperation.FLATTEN && call.arguments().size() == 1
					&& call.arguments().get(0) instanceof RuntimeListExpression listExpr) {
				return listExpr.elements();
			}
		}
		if (expr instanceof RuntimeInvocationExpression inv && inv.function().isPresent()
				&& inv.namedArguments().isEmpty()) {
			RuntimeBuiltinOperation op = RuntimeBuiltinOperation.find(inv.function().get()).orElse(null);
			if (op == RuntimeBuiltinOperation.CONCATENATE) {
				return inv.positionalArguments();
			}
			if (op == RuntimeBuiltinOperation.FLATTEN && inv.positionalArguments().size() == 1
					&& inv.positionalArguments().get(0) instanceof RuntimeListExpression listExpr) {
				return listExpr.elements();
			}
		}
		return null;
	}

	private String emitMean(List<RuntimeExpression> argExprs, List<String> args) {
		if (args.size() > 1) {
			return "((" + String.join(" + ", args) + ") / CAST(" + args.size() + " AS " + options.decimalTypeSql()
					+ "))";
		}
		return registerUnnest("UNNEST(" + args.get(0) + ") AS _mt(_me)", "AVG(_me)", null);
	}

	private String emitSort(List<RuntimeExpression> argExprs, Map<Integer, String> localBindings) {
		if (argExprs.isEmpty() || argExprs.size() > 2) {
			throw new UnsupportedFlinkSqlException("sort() arity " + argExprs.size());
		}
		RuntimeExpression listExpr = argExprs.get(0);
		String listSql = emitExpression(listExpr, localBindings);
		if (argExprs.size() == 1) {
			return "ARRAY_SORT(" + listSql + ")";
		}
		RuntimeFunctionDefinition cmp = resolveTargetFunction(argExprs.get(1));
		if (cmp == null || cmp.parameters().size() != 2 || cmp.body().isEmpty()) {
			throw new UnsupportedFlinkSqlException("Dynamic sort() comparator requires hybrid fallback");
		}
		int p0 = cmp.parameters().get(0).localSlot();
		int p1 = cmp.parameters().get(1).localSlot();
		RuntimeExpression body = cmp.body().get();
		if (body instanceof RuntimeBinaryExpression bin) {
			boolean asc = bin.operator() == RuntimeBinaryOperator.LESS
					|| bin.operator() == RuntimeBinaryOperator.LESS_EQUAL;
			boolean desc = bin.operator() == RuntimeBinaryOperator.GREATER
					|| bin.operator() == RuntimeBinaryOperator.GREATER_EQUAL;
			if (asc || desc) {
				if (bin.left() instanceof RuntimeLocalReference l && l.localSlot() == p0
						&& bin.right() instanceof RuntimeLocalReference r && r.localSlot() == p1) {
					return asc ? "ARRAY_SORT(" + listSql + ")" : "ARRAY_REVERSE(ARRAY_SORT(" + listSql + "))";
				}
				if (bin.left() instanceof RuntimePathExpression lp && lp.source() instanceof RuntimeLocalReference l
						&& l.localSlot() == p0 && bin.right() instanceof RuntimePathExpression rp
						&& rp.source() instanceof RuntimeLocalReference r && r.localSlot() == p1
						&& lp.member().equals(rp.member())) {
					RuntimeType elemType = inferListElementType(listExpr);
					if (elemType == null) {
						elemType = RuntimeType.scalar(RuntimeTypeKind.STRING);
					}
					String elemTypeSql = FlinkSqlTypeMapper.toFlinkSqlType(elemType, options);
					String field = lp.member();
					String col = "__dmn_un_" + (++unnestSeq);
					String colQuoted = FlinkSqlTypeMapper.quoteIdentifier(col);
					UnnestBinding ub = buildUnnestBinding(listSql, elemType, "_srt_t_" + unnestSeq,
							"_srt_e_" + unnestSeq);
					String keySql = "(" + ub.elementSql() + ")." + FlinkSqlTypeMapper.quoteIdentifier(field);
					String dir = asc ? "ASC" : "DESC";
					String subquery = "SELECT `__dmn_row_id`, ARRAY_AGG(_srt_row) AS " + colQuoted
							+ " FROM (SELECT `__dmn_row_id`, " + ub.elementSql() + " AS _srt_row, "
							+ "ROW_NUMBER() OVER (PARTITION BY `__dmn_row_id` ORDER BY " + keySql + " " + dir
							+ ") AS _srt_rn FROM {prevCte} LEFT JOIN " + ub.fromClause()
							+ " ON TRUE) GROUP BY `__dmn_row_id`";
					pendingUnnests.add(new UnnestStep(col, "", "", null, subquery));
					return "(CASE WHEN (" + listSql + ") IS NULL THEN CAST(NULL AS ARRAY<" + elemTypeSql
							+ ">) ELSE COALESCE(" + colQuoted + ", " + emptyArraySql(elemTypeSql) + ") END)";
				}
			}
		}
		// Predicate-first comparator: function(a, b) if pred(a) then true else false
		RuntimeExpression predExpr = null;
		if (body instanceof RuntimeConditionalExpression cond && cond.thenExpression() instanceof RuntimeConstant tc
				&& tc.kind() == RuntimeConstantKind.BOOLEAN && Boolean.parseBoolean(tc.value())
				&& cond.elseExpression() instanceof RuntimeConstant ec && ec.kind() == RuntimeConstantKind.BOOLEAN
				&& !Boolean.parseBoolean(ec.value())) {
			predExpr = cond.condition();
		}
		if (predExpr != null) {
			RuntimeType elemType = inferListElementType(listExpr);
			if (elemType == null) {
				elemType = RuntimeType.scalar(RuntimeTypeKind.STRING);
			}
			String elemTypeSql = FlinkSqlTypeMapper.toFlinkSqlType(elemType, options);
			String emptySql = emptyArraySql(elemTypeSql);
			if (listExpr instanceof RuntimeListExpression litList) {
				if (litList.elements().isEmpty()) {
					return emptySql;
				}
				StringJoiner firstArr = new StringJoiner(", ", "ARRAY[", "]");
				StringJoiner restArr = new StringJoiner(", ", "ARRAY[", "]");
				for (RuntimeExpression elem : litList.elements()) {
					String eSql = "CAST(" + emitExpression(elem, localBindings) + " AS " + elemTypeSql + ")";
					Map<Integer, String> predLocals = new HashMap<>(localBindings);
					predLocals.put(p0, eSql);
					String condSql = emitExpression(predExpr, predLocals);
					firstArr.add(
							"CASE WHEN (" + condSql + ") THEN " + eSql + " ELSE CAST(NULL AS " + elemTypeSql + ") END");
					restArr.add("CASE WHEN NOT COALESCE((" + condSql + "), FALSE) THEN " + eSql + " ELSE CAST(NULL AS "
							+ elemTypeSql + ") END");
				}
				return "ARRAY_CONCAT(ARRAY_REMOVE(" + firstArr + ", CAST(NULL AS " + elemTypeSql + ")), ARRAY_REMOVE("
						+ restArr + ", CAST(NULL AS " + elemTypeSql + ")))";
			}
			int seq = unnestSeq + 1;
			UnnestBinding ub = buildUnnestBinding(listSql, elemType, "_sp_t_" + seq, "_sp_e_" + seq);
			Map<Integer, String> predLocals = new HashMap<>(localBindings);
			predLocals.put(p0, ub.elementSql());
			String condSql = emitExpression(predExpr, predLocals);
			String castElem = "CAST(" + ub.elementSql() + " AS " + elemTypeSql + ")";
			String firstCol = registerUnnest(ub.fromClause(), "COALESCE(ARRAY_AGG(" + castElem + "), " + emptySql + ")",
					"(" + condSql + ")");
			String restCol = registerUnnest(ub.fromClause(), "COALESCE(ARRAY_AGG(" + castElem + "), " + emptySql + ")",
					"(NOT COALESCE((" + condSql + "), FALSE))");
			return "ARRAY_CONCAT(COALESCE(" + firstCol + ", " + emptySql + "), COALESCE(" + restCol + ", " + emptySql
					+ "))";
		}
		throw new UnsupportedFlinkSqlException("Unsupported sort() comparator requires hybrid fallback");
	}

	private String emitGetValue(RuntimeExpression ctxExpr, RuntimeExpression keyExpr, String ctxSql, String keySql) {
		if (keyExpr instanceof RuntimeConstant kc && kc.kind() == RuntimeConstantKind.STRING) {
			return ctxSql + "." + FlinkSqlTypeMapper.quoteIdentifier(kc.value());
		}
		if (ctxExpr.type().kind() == RuntimeTypeKind.CONTEXT && !ctxExpr.type().fieldLayout().isEmpty()) {
			StringBuilder sb = new StringBuilder("(CASE");
			for (RuntimeField f : ctxExpr.type().fieldLayout()) {
				sb.append(" WHEN CAST(").append(keySql).append(" AS STRING) = ")
						.append(FlinkSqlTypeMapper.quoteStringLiteral(f.name())).append(" THEN ").append(ctxSql)
						.append('.').append(FlinkSqlTypeMapper.quoteIdentifier(f.name()));
			}
			sb.append(" ELSE CAST(NULL AS STRING) END)");
			return sb.toString();
		}
		throw new UnsupportedFlinkSqlException("Dynamic get value() over untyped context requires hybrid fallback");
	}

	private static List<Integer> priorityRuleOrder(RuntimeDecisionTable table) {
		List<Integer> order = new ArrayList<>();
		for (int i = 0; i < table.rules().size(); i++) {
			order.add(i);
		}
		order.sort(java.util.Comparator.comparingInt(idx -> computeRulePriorityRank(table, table.rules().get(idx))));
		return order;
	}

	private static int computeRulePriorityRank(RuntimeDecisionTable table, RuntimeDecisionTableRule rule) {
		int rank = 0;
		for (int o = 0; o < table.outputs().size(); o++) {
			RuntimeDecisionTableOutput out = table.outputs().get(o);
			if (out.allowedValues().isPresent() && o < rule.outputEntries().size()) {
				RuntimeExpression outExpr = rule.outputEntries().get(o);
				if (outExpr instanceof RuntimeConstant rc) {
					List<String> allowed = extractAllowedValues(out.allowedValues().get());
					int idx = allowed.indexOf(rc.value());
					int pos = idx >= 0 ? idx : 999;
					rank = rank * 1000 + pos;
				}
			}
		}
		return rank;
	}

	private static List<String> extractAllowedValues(RuntimeUnaryTests tests) {
		List<String> list = new ArrayList<>();
		for (RuntimeUnaryTest test : tests.tests()) {
			if (test instanceof RuntimeComparisonUnaryTest comp && comp.endpoint() instanceof RuntimeConstant rc) {
				list.add(rc.value());
			} else if (test instanceof RuntimeExpressionUnaryTest expr
					&& expr.expression() instanceof RuntimeConstant rc) {
				list.add(rc.value());
			}
		}
		return list;
	}
}
