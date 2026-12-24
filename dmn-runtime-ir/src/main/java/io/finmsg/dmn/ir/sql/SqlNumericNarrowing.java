package io.finmsg.dmn.ir.sql;

import io.finmsg.dmn.ir.RuntimeBinaryExpression;
import io.finmsg.dmn.ir.RuntimeBinaryOperator;
import io.finmsg.dmn.ir.RuntimeBkm;
import io.finmsg.dmn.ir.RuntimeComparisonUnaryTest;
import io.finmsg.dmn.ir.RuntimeConditionalExpression;
import io.finmsg.dmn.ir.RuntimeConstant;
import io.finmsg.dmn.ir.RuntimeConstantKind;
import io.finmsg.dmn.ir.RuntimeContextExpression;
import io.finmsg.dmn.ir.RuntimeDecision;
import io.finmsg.dmn.ir.RuntimeDecisionTable;
import io.finmsg.dmn.ir.RuntimeDecisionTableRule;
import io.finmsg.dmn.ir.RuntimeExpression;
import io.finmsg.dmn.ir.RuntimeExpressionUnaryTest;
import io.finmsg.dmn.ir.RuntimeFunctionCall;
import io.finmsg.dmn.ir.RuntimeListExpression;
import io.finmsg.dmn.ir.RuntimeModel;
import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import io.finmsg.dmn.ir.RuntimeRangeUnaryTest;
import io.finmsg.dmn.ir.RuntimeUnaryExpression;
import io.finmsg.dmn.ir.RuntimeUnaryTest;
import io.finmsg.dmn.ir.RuntimeUnaryTests;
import java.math.BigDecimal;
import java.util.Locale;
import java.util.Objects;

/**
 * Static numeric precision narrowing ({@code SQL-OPT-02}) for Apache Flink SQL
 * ({@code DecimalData.isCompact(precision) <=> precision <= 18}) and Apache
 * Spark SQL ({@code Decimal.MAX_LONG_DIGITS = 18}).
 *
 * <p>
 * When a DMN model's numeric literals and operations remain comfortably within
 * compact 64-bit decimal bounds ({@code DECIMAL(18, s)}), Flink and Spark store
 * decimals in unboxed primitive {@code long} registers instead of
 * heap-allocating {@code java.math.BigDecimal} instances per row and per
 * operator.
 */
public final class SqlNumericNarrowing {

	public static final int COMPACT_DECIMAL_PRECISION = 18;
	public static final int WIDE_DECIMAL_PRECISION = 38;
	public static final int WIDE_DECIMAL_SCALE = 10;

	public record DecimalSpec(int precision, int scale, boolean compact) {
		public String toSqlType() {
			return "DECIMAL(" + precision + ", " + scale + ")";
		}
	}

	private SqlNumericNarrowing() {
	}

	/**
	 * Infers whether {@code model} can safely execute with compact unboxed
	 * {@code DECIMAL(18, s)} arithmetic or requires wide {@code DECIMAL(38, 10)}.
	 */
	public static DecimalSpec inferCompactDecimal(RuntimeOptimizedModel optimizedModel) {
		Objects.requireNonNull(optimizedModel, "optimizedModel");
		return inferCompactDecimal(optimizedModel.model());
	}

	public static DecimalSpec inferCompactDecimal(RuntimeModel model) {
		Objects.requireNonNull(model, "model");
		Accumulator acc = new Accumulator();
		for (RuntimeDecision decision : model.decisions()) {
			decision.expression().ifPresent(acc::visitExpression);
			decision.decisionTable().ifPresent(acc::visitDecisionTable);
		}
		for (RuntimeBkm bkm : model.businessKnowledgeModels()) {
			bkm.function().ifPresent(fn -> fn.body().ifPresent(acc::visitExpression));
		}
		if (acc.requiresWide || acc.maxScale > 6 || acc.maxIntegralDigits > 9) {
			return new DecimalSpec(WIDE_DECIMAL_PRECISION, WIDE_DECIMAL_SCALE, false);
		}
		int inferredScale = acc.sawDivision
				? Math.max(4, Math.min(6, acc.maxScale + 2))
				: Math.max(2, Math.min(6, acc.maxScale));
		return new DecimalSpec(COMPACT_DECIMAL_PRECISION, inferredScale, true);
	}

	private static final class Accumulator {
		int maxScale = 0;
		int maxIntegralDigits = 1;
		boolean sawDivision = false;
		boolean requiresWide = false;

		void visitDecisionTable(RuntimeDecisionTable table) {
			for (var in : table.inputs()) {
				visitExpression(in.expression());
			}
			for (RuntimeDecisionTableRule rule : table.rules()) {
				for (RuntimeUnaryTests ut : rule.inputEntries()) {
					for (RuntimeUnaryTest t : ut.tests()) {
						if (t instanceof RuntimeComparisonUnaryTest cmp) {
							visitExpression(cmp.endpoint());
						} else if (t instanceof RuntimeRangeUnaryTest rt) {
							rt.range().lower().ifPresent(this::visitExpression);
							rt.range().upper().ifPresent(this::visitExpression);
						} else if (t instanceof RuntimeExpressionUnaryTest et) {
							visitExpression(et.expression());
						}
					}
				}
				for (RuntimeExpression out : rule.outputEntries()) {
					visitExpression(out);
				}
			}
			for (var out : table.outputs()) {
				out.defaultValue().ifPresent(this::visitExpression);
			}
		}

		void visitExpression(RuntimeExpression expr) {
			if (expr == null || requiresWide) {
				return;
			}
			if (expr instanceof RuntimeConstant c && c.kind() == RuntimeConstantKind.NUMBER) {
				try {
					BigDecimal bd = new BigDecimal(c.value()).stripTrailingZeros();
					int scale = Math.max(0, bd.scale());
					int intDigits = Math.max(1, bd.precision() - bd.scale());
					maxScale = Math.max(maxScale, scale);
					maxIntegralDigits = Math.max(maxIntegralDigits, intDigits);
				} catch (NumberFormatException ignored) {
					requiresWide = true;
				}
			} else if (expr instanceof RuntimeBinaryExpression b) {
				if (b.operator() == RuntimeBinaryOperator.POWER) {
					requiresWide = true;
					return;
				}
				if (b.operator() == RuntimeBinaryOperator.DIVIDE) {
					sawDivision = true;
				}
				visitExpression(b.left());
				visitExpression(b.right());
			} else if (expr instanceof RuntimeUnaryExpression u) {
				visitExpression(u.operand());
			} else if (expr instanceof RuntimeConditionalExpression iff) {
				visitExpression(iff.condition());
				visitExpression(iff.thenExpression());
				visitExpression(iff.elseExpression());
			} else if (expr instanceof RuntimeFunctionCall fn) {
				String name = fn.function().toLowerCase(Locale.ROOT);
				if (name.equals("exp") || name.equals("log") || name.equals("product") || name.equals("stddev")) {
					requiresWide = true;
					return;
				}
				for (RuntimeExpression arg : fn.arguments()) {
					visitExpression(arg);
				}
			} else if (expr instanceof RuntimeListExpression list) {
				for (RuntimeExpression el : list.elements()) {
					visitExpression(el);
				}
			} else if (expr instanceof RuntimeContextExpression ctx) {
				for (var entry : ctx.entries()) {
					visitExpression(entry.expression());
				}
			}
		}
	}
}
