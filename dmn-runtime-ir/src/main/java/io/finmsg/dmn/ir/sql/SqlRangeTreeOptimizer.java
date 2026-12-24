package io.finmsg.dmn.ir.sql;

import io.finmsg.dmn.ir.RuntimeComparisonUnaryTest;
import io.finmsg.dmn.ir.RuntimeConstant;
import io.finmsg.dmn.ir.RuntimeConstantKind;
import io.finmsg.dmn.ir.RuntimeDecisionTable;
import io.finmsg.dmn.ir.RuntimeDecisionTableRule;
import io.finmsg.dmn.ir.RuntimeExpression;
import io.finmsg.dmn.ir.RuntimeExpressionUnaryTest;
import io.finmsg.dmn.ir.RuntimeHitPolicy;
import io.finmsg.dmn.ir.RuntimeRangeBoundary;
import io.finmsg.dmn.ir.RuntimeRangeExpression;
import io.finmsg.dmn.ir.RuntimeRangeUnaryTest;
import io.finmsg.dmn.ir.RuntimeUnaryExpression;
import io.finmsg.dmn.ir.RuntimeUnaryOperator;
import io.finmsg.dmn.ir.RuntimeUnaryTest;
import io.finmsg.dmn.ir.RuntimeUnaryTests;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;

/**
 * Shared balanced binary range-tree lowering ({@code SQL-OPT-02}) for
 * single-input numeric decision tables across Spark SQL, Apache Flink SQL, and
 * Microsoft KQL.
 *
 * <p>
 * When a {@code UNIQUE}, {@code FIRST}, or {@code ANY} decision table has a
 * single numeric input with {@code >= 4} statically provable non-overlapping
 * constant numeric intervals (optionally followed by a trailing wildcard
 * catch-all rule), this optimizer lowers the {@code O(N)} linear
 * {@code CASE WHEN} / {@code case(...)} chain into an {@code O(log N)} balanced
 * binary search tree while preserving exact DMN {@code null} and boundary
 * semantics.
 */
public final class SqlRangeTreeOptimizer {

	/**
	 * Minimum rule count before replacing a flat linear {@code CASE WHEN} chain
	 * with a nested balanced binary search tree. Small tables ({@code < 16} rules)
	 * compile and optimize faster as flat {@code CASE} expressions in Calcite and
	 * Catalyst, whereas large range tables ({@code >= 16} rules) benefit from
	 * {@code O(log N)} comparison depth.
	 */
	public static final int DEFAULT_MIN_RULES = 16;

	public record NumericInterval(int ruleIndex, BigDecimal lower, boolean lowerInclusive, BigDecimal upper,
			boolean upperInclusive) {
	}

	public record RangeTreePlan(List<NumericInterval> sortedIntervals, OptionalInt catchAllRuleIndex) {
		public RangeTreePlan {
			sortedIntervals = List.copyOf(Objects.requireNonNull(sortedIntervals, "sortedIntervals"));
			Objects.requireNonNull(catchAllRuleIndex, "catchAllRuleIndex");
		}
	}

	private SqlRangeTreeOptimizer() {
	}

	/**
	 * Analyzes {@code table} and returns a verified non-overlapping
	 * {@link RangeTreePlan} if the table qualifies for balanced binary range-tree
	 * lowering.
	 */
	public static Optional<RangeTreePlan> analyze(RuntimeDecisionTable table) {
		return analyze(table, DEFAULT_MIN_RULES);
	}

	public static Optional<RangeTreePlan> analyze(RuntimeDecisionTable table, int minRules) {
		Objects.requireNonNull(table, "table");
		RuntimeHitPolicy hp = table.hitPolicy();
		if (hp != RuntimeHitPolicy.UNIQUE && hp != RuntimeHitPolicy.FIRST && hp != RuntimeHitPolicy.ANY) {
			return Optional.empty();
		}
		if (table.inputs().size() != 1 || table.rules().size() < minRules) {
			return Optional.empty();
		}

		List<NumericInterval> intervals = new ArrayList<>();
		OptionalInt catchAll = OptionalInt.empty();
		List<RuntimeDecisionTableRule> rules = table.rules();

		for (int i = 0; i < rules.size(); i++) {
			RuntimeUnaryTests cell = rules.get(i).inputEntries().get(0);
			if (cell.wildcard()) {
				if (i == rules.size() - 1 && catchAll.isEmpty()) {
					catchAll = OptionalInt.of(i);
					continue;
				}
				return Optional.empty();
			}
			if (cell.negated() || cell.tests().size() != 1) {
				return Optional.empty();
			}
			Optional<NumericInterval> parsed = extractInterval(i, cell.tests().get(0));
			if (parsed.isEmpty()) {
				return Optional.empty();
			}
			intervals.add(parsed.get());
		}

		if (intervals.size() < minRules) {
			return Optional.empty();
		}

		intervals.sort(Comparator.comparing(NumericInterval::lower, Comparator.nullsFirst(BigDecimal::compareTo))
				.thenComparing(iv -> !iv.lowerInclusive())
				.thenComparing(NumericInterval::upper, Comparator.nullsLast(BigDecimal::compareTo))
				.thenComparing(NumericInterval::upperInclusive));

		// Verify strict non-overlap between every adjacent pair
		for (int i = 0; i < intervals.size() - 1; i++) {
			NumericInterval prev = intervals.get(i);
			NumericInterval next = intervals.get(i + 1);
			if (prev.upper() == null || next.lower() == null) {
				return Optional.empty();
			}
			int cmp = prev.upper().compareTo(next.lower());
			if (cmp > 0 || (cmp == 0 && prev.upperInclusive() && next.lowerInclusive())) {
				return Optional.empty();
			}
		}

		return Optional.of(new RangeTreePlan(intervals, catchAll));
	}

	/**
	 * Emits a balanced binary {@code CASE WHEN} tree for Spark SQL or Flink SQL.
	 */
	public static String emitSqlBinaryTree(RangeTreePlan plan, String inputExpr, List<String> ruleConditions,
			List<String> ruleOutputs, String defaultOutput, Function<BigDecimal, String> literalFormatter) {
		String fallback = plan.catchAllRuleIndex().isPresent()
				? ruleOutputs.get(plan.catchAllRuleIndex().getAsInt())
				: defaultOutput;
		String body = emitSqlNode(plan.sortedIntervals(), 0, plan.sortedIntervals().size() - 1, inputExpr,
				ruleConditions, ruleOutputs, fallback, literalFormatter);
		return "(CASE WHEN (" + inputExpr + ") IS NULL THEN " + fallback + " ELSE " + body + " END)";
	}

	/**
	 * Emits a balanced binary {@code iff(...)} tree for Microsoft KQL.
	 */
	public static String emitKqlBinaryTree(RangeTreePlan plan, String inputExpr, List<String> ruleConditions,
			List<String> ruleOutputs, String defaultOutput, Function<BigDecimal, String> literalFormatter) {
		String fallback = plan.catchAllRuleIndex().isPresent()
				? ruleOutputs.get(plan.catchAllRuleIndex().getAsInt())
				: defaultOutput;
		String body = emitKqlNode(plan.sortedIntervals(), 0, plan.sortedIntervals().size() - 1, inputExpr,
				ruleConditions, ruleOutputs, fallback, literalFormatter);
		return "iff(isnull(" + inputExpr + "), " + fallback + ", " + body + ")";
	}

	private static String emitSqlNode(List<NumericInterval> sorted, int lo, int hi, String inputExpr,
			List<String> ruleConditions, List<String> ruleOutputs, String fallback,
			Function<BigDecimal, String> literalFormatter) {
		if (lo == hi) {
			int idx = sorted.get(lo).ruleIndex();
			return "(CASE WHEN " + ruleConditions.get(idx) + " THEN " + ruleOutputs.get(idx) + " ELSE " + fallback
					+ " END)";
		}
		int mid = (lo + hi) >>> 1;
		NumericInterval leftMax = sorted.get(mid);
		String op = leftMax.upperInclusive() ? " <= " : " < ";
		String pivot = literalFormatter.apply(leftMax.upper());
		String left = emitSqlNode(sorted, lo, mid, inputExpr, ruleConditions, ruleOutputs, fallback, literalFormatter);
		String right = emitSqlNode(sorted, mid + 1, hi, inputExpr, ruleConditions, ruleOutputs, fallback,
				literalFormatter);
		return "(CASE WHEN (" + inputExpr + ")" + op + pivot + " THEN " + left + " ELSE " + right + " END)";
	}

	private static String emitKqlNode(List<NumericInterval> sorted, int lo, int hi, String inputExpr,
			List<String> ruleConditions, List<String> ruleOutputs, String fallback,
			Function<BigDecimal, String> literalFormatter) {
		if (lo == hi) {
			int idx = sorted.get(lo).ruleIndex();
			return "iff(" + ruleConditions.get(idx) + ", " + ruleOutputs.get(idx) + ", " + fallback + ")";
		}
		int mid = (lo + hi) >>> 1;
		NumericInterval leftMax = sorted.get(mid);
		String op = leftMax.upperInclusive() ? " <= " : " < ";
		String pivot = literalFormatter.apply(leftMax.upper());
		String left = emitKqlNode(sorted, lo, mid, inputExpr, ruleConditions, ruleOutputs, fallback, literalFormatter);
		String right = emitKqlNode(sorted, mid + 1, hi, inputExpr, ruleConditions, ruleOutputs, fallback,
				literalFormatter);
		return "iff((" + inputExpr + ")" + op + pivot + ", " + left + ", " + right + ")";
	}

	private static Optional<NumericInterval> extractInterval(int ruleIndex, RuntimeUnaryTest test) {
		if (test instanceof RuntimeComparisonUnaryTest cmp) {
			Optional<BigDecimal> v = extractConstantNumber(cmp.endpoint());
			if (v.isEmpty()) {
				return Optional.empty();
			}
			BigDecimal n = v.get();
			return switch (cmp.operator()) {
				case EQUAL -> Optional.of(new NumericInterval(ruleIndex, n, true, n, true));
				case LESS -> Optional.of(new NumericInterval(ruleIndex, null, false, n, false));
				case LESS_EQUAL -> Optional.of(new NumericInterval(ruleIndex, null, false, n, true));
				case GREATER -> Optional.of(new NumericInterval(ruleIndex, n, false, null, false));
				case GREATER_EQUAL -> Optional.of(new NumericInterval(ruleIndex, n, true, null, false));
				case NOT_EQUAL -> Optional.empty();
			};
		}
		if (test instanceof RuntimeRangeUnaryTest rt) {
			RuntimeRangeExpression r = rt.range();
			BigDecimal low = null;
			if (r.lower().isPresent()) {
				Optional<BigDecimal> parsedLow = extractConstantNumber(r.lower().get());
				if (parsedLow.isEmpty()) {
					return Optional.empty();
				}
				low = parsedLow.get();
			}
			BigDecimal high = null;
			if (r.upper().isPresent()) {
				Optional<BigDecimal> parsedHigh = extractConstantNumber(r.upper().get());
				if (parsedHigh.isEmpty()) {
					return Optional.empty();
				}
				high = parsedHigh.get();
			}
			boolean lowInc = r.lowerBoundary() == RuntimeRangeBoundary.CLOSED;
			boolean highInc = r.upperBoundary() == RuntimeRangeBoundary.CLOSED;
			if (low != null && high != null) {
				int c = low.compareTo(high);
				if (c > 0 || (c == 0 && !(lowInc && highInc))) {
					return Optional.empty();
				}
			}
			return Optional.of(new NumericInterval(ruleIndex, low, lowInc, high, highInc));
		}
		if (test instanceof RuntimeExpressionUnaryTest exprTest) {
			Optional<BigDecimal> v = extractConstantNumber(exprTest.expression());
			if (v.isPresent()) {
				BigDecimal n = v.get();
				return Optional.of(new NumericInterval(ruleIndex, n, true, n, true));
			}
		}
		return Optional.empty();
	}

	private static Optional<BigDecimal> extractConstantNumber(RuntimeExpression expr) {
		if (expr instanceof RuntimeConstant c && c.kind() == RuntimeConstantKind.NUMBER) {
			try {
				return Optional.of(new BigDecimal(c.value()));
			} catch (NumberFormatException ex) {
				return Optional.empty();
			}
		}
		if (expr instanceof RuntimeUnaryExpression u && u.operator() == RuntimeUnaryOperator.NEGATE) {
			return extractConstantNumber(u.operand()).map(BigDecimal::negate);
		}
		return Optional.empty();
	}
}
