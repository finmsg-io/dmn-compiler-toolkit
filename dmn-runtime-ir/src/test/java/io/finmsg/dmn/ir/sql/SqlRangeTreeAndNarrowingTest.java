package io.finmsg.dmn.ir.sql;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.ir.RuntimeAggregation;
import io.finmsg.dmn.ir.RuntimeBinaryExpression;
import io.finmsg.dmn.ir.RuntimeBinaryOperator;
import io.finmsg.dmn.ir.RuntimeComparisonUnaryTest;
import io.finmsg.dmn.ir.RuntimeConstant;
import io.finmsg.dmn.ir.RuntimeConstantKind;
import io.finmsg.dmn.ir.RuntimeDecision;
import io.finmsg.dmn.ir.RuntimeDecisionTable;
import io.finmsg.dmn.ir.RuntimeDecisionTableInput;
import io.finmsg.dmn.ir.RuntimeDecisionTableOutput;
import io.finmsg.dmn.ir.RuntimeDecisionTableRule;
import io.finmsg.dmn.ir.RuntimeHitPolicy;
import io.finmsg.dmn.ir.RuntimeInput;
import io.finmsg.dmn.ir.RuntimeModel;
import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import io.finmsg.dmn.ir.RuntimeRangeBoundary;
import io.finmsg.dmn.ir.RuntimeRangeExpression;
import io.finmsg.dmn.ir.RuntimeRangeUnaryTest;
import io.finmsg.dmn.ir.RuntimeType;
import io.finmsg.dmn.ir.RuntimeTypeKind;
import io.finmsg.dmn.ir.RuntimeUnaryTestOperator;
import io.finmsg.dmn.ir.RuntimeUnaryTests;
import io.finmsg.dmn.ir.RuntimeValueReference;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SqlRangeTreeAndNarrowingTest {

	private static RuntimeConstant num(String v) {
		return new RuntimeConstant(RuntimeConstantKind.NUMBER, v, RuntimeType.scalar(RuntimeTypeKind.NUMBER));
	}

	private static RuntimeConstant str(String v) {
		return new RuntimeConstant(RuntimeConstantKind.STRING, v, RuntimeType.scalar(RuntimeTypeKind.STRING));
	}

	private static RuntimeDecisionTable trafficTable(boolean overlapping) {
		RuntimeType numType = RuntimeType.scalar(RuntimeTypeKind.NUMBER);
		RuntimeType strType = RuntimeType.scalar(RuntimeTypeKind.STRING);
		RuntimeDecisionTableInput input = new RuntimeDecisionTableInput(new RuntimeValueReference(0, numType),
				Optional.empty(), numType);
		RuntimeDecisionTableOutput output = new RuntimeDecisionTableOutput(Optional.of("tier"), strType,
				Optional.empty(), Optional.empty());

		RuntimeDecisionTableRule r1 = new RuntimeDecisionTableRule(0,
				List.of(new RuntimeUnaryTests(false, false,
						List.of(new RuntimeComparisonUnaryTest(RuntimeUnaryTestOperator.LESS_EQUAL, num("0"))))),
				List.of(str("NONE")), List.of());
		RuntimeDecisionTableRule r2 = new RuntimeDecisionTableRule(1, List.of(new RuntimeUnaryTests(false, false,
				List.of(new RuntimeRangeUnaryTest(new RuntimeRangeExpression(Optional.of(num("0")),
						Optional.of(num("10")), overlapping ? RuntimeRangeBoundary.CLOSED : RuntimeRangeBoundary.OPEN,
						RuntimeRangeBoundary.CLOSED, numType))))),
				List.of(str("LOW")), List.of());
		RuntimeDecisionTableRule r3 = new RuntimeDecisionTableRule(2, List.of(new RuntimeUnaryTests(false, false,
				List.of(new RuntimeRangeUnaryTest(new RuntimeRangeExpression(Optional.of(num("10")),
						Optional.of(num("20")), RuntimeRangeBoundary.OPEN, RuntimeRangeBoundary.CLOSED, numType))))),
				List.of(str("MED")), List.of());
		RuntimeDecisionTableRule r4 = new RuntimeDecisionTableRule(3,
				List.of(new RuntimeUnaryTests(false, false,
						List.of(new RuntimeComparisonUnaryTest(RuntimeUnaryTestOperator.GREATER, num("20"))))),
				List.of(str("HIGH")), List.of());

		return new RuntimeDecisionTable(RuntimeHitPolicy.UNIQUE, Optional.<RuntimeAggregation>empty(), List.of(input),
				List.of(output), List.of(r1, r2, r3, r4), 0);
	}

	@Test
	void buildsBalancedBinaryTreeForNonOverlappingRangesInSqlAndKql() {
		RuntimeDecisionTable table = trafficTable(false);
		// Small 4-rule tables stay flat by default (DEFAULT_MIN_RULES = 16)
		assertThat(SqlRangeTreeOptimizer.analyze(table)).isEmpty();
		Optional<SqlRangeTreeOptimizer.RangeTreePlan> planOpt = SqlRangeTreeOptimizer.analyze(table, 4);
		assertThat(planOpt).isPresent();
		SqlRangeTreeOptimizer.RangeTreePlan plan = planOpt.get();
		assertThat(plan.sortedIntervals()).hasSize(4);

		List<String> conds = List.of("`x` <= 0", "`x` > 0 AND `x` <= 10", "`x` > 10 AND `x` <= 20", "`x` > 20");
		List<String> outs = List.of("'NONE'", "'LOW'", "'MED'", "'HIGH'");
		String sql = SqlRangeTreeOptimizer.emitSqlBinaryTree(plan, "`x`", conds, outs, "CAST(NULL AS STRING)",
				BigDecimal::toPlainString);
		assertThat(sql).startsWith("(CASE WHEN (`x`) IS NULL THEN").contains("(`x`) <= 10");

		String kql = SqlRangeTreeOptimizer.emitKqlBinaryTree(plan, "x", conds, outs, "string(null)",
				v -> "decimal(" + v.toPlainString() + ")");
		assertThat(kql).startsWith("iff(isnull(x),").contains("(x) <= decimal(10)");
	}

	@Test
	void rejectsOverlappingIntervals() {
		assertThat(SqlRangeTreeOptimizer.analyze(trafficTable(true))).isEmpty();
	}

	@Test
	void infersCompactDecimalForBoundedModelsAndWideForExponents() {
		RuntimeType numType = RuntimeType.scalar(RuntimeTypeKind.NUMBER);
		RuntimeInput in = new RuntimeInput(0, 0, numType);
		RuntimeDecision boundedDec = new RuntimeDecision(1, 1, numType, List.of(), Optional.empty(),
				Optional.of(trafficTable(false)), 0);
		RuntimeOptimizedModel boundedModel = new RuntimeOptimizedModel(
				new RuntimeModel(List.of(in), List.of(boundedDec), List.of(), List.of(1), 2), List.of(), List.of(),
				List.of());

		SqlNumericNarrowing.DecimalSpec compact = SqlNumericNarrowing.inferCompactDecimal(boundedModel);
		assertThat(compact.compact()).isTrue();
		assertThat(compact.precision()).isEqualTo(18);
		assertThat(compact.toSqlType()).isEqualTo("DECIMAL(18, 2)");

		RuntimeBinaryExpression expExpr = new RuntimeBinaryExpression(RuntimeBinaryOperator.POWER,
				new RuntimeValueReference(0, numType), num("5"), numType);
		RuntimeDecision wideDec = new RuntimeDecision(1, 1, numType, List.of(), Optional.of(expExpr), Optional.empty(),
				0);
		RuntimeOptimizedModel wideModel = new RuntimeOptimizedModel(
				new RuntimeModel(List.of(in), List.of(wideDec), List.of(), List.of(1), 2), List.of(), List.of(),
				List.of());

		SqlNumericNarrowing.DecimalSpec wide = SqlNumericNarrowing.inferCompactDecimal(wideModel);
		assertThat(wide.compact()).isFalse();
		assertThat(wide.precision()).isEqualTo(38);
	}
}
