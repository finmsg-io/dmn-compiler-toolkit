package io.finmsg.dmn.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.ir.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DmnRuntimeTracingTest {
	@Test
	void firstHitPolicyDistinguishesMatchedAndSelectedRulesAndPreservesResult() {
		var numType = RuntimeType.scalar(RuntimeTypeKind.NUMBER);
		var strType = RuntimeType.scalar(RuntimeTypeKind.STRING);
		var input = new RuntimeInput(0, 0, numType);

		var table = new RuntimeDecisionTable(RuntimeHitPolicy.FIRST, Optional.empty(),
				List.of(new RuntimeDecisionTableInput(new RuntimeValueReference(0, numType), Optional.empty(),
						numType)),
				List.of(new RuntimeDecisionTableOutput(Optional.of("Tier"), strType, Optional.empty(),
						Optional.of(new RuntimeConstant(RuntimeConstantKind.STRING, "DEFAULT", strType)))),
				List.of(new RuntimeDecisionTableRule(0,
						List.of(new RuntimeUnaryTests(false, false,
								List.of(new RuntimeComparisonUnaryTest(RuntimeUnaryTestOperator.GREATER_EQUAL,
										new RuntimeConstant(RuntimeConstantKind.NUMBER, "100", numType))))),
						List.of(new RuntimeConstant(RuntimeConstantKind.STRING, "HIGH", strType)), List.of()),
						new RuntimeDecisionTableRule(1,
								List.of(new RuntimeUnaryTests(false, false,
										List.of(new RuntimeComparisonUnaryTest(RuntimeUnaryTestOperator.GREATER_EQUAL,
												new RuntimeConstant(RuntimeConstantKind.NUMBER, "50", numType))))),
								List.of(new RuntimeConstant(RuntimeConstantKind.STRING, "MEDIUM", strType)), List.of()),
						new RuntimeDecisionTableRule(2, List.of(new RuntimeUnaryTests(true, false, List.of())),
								List.of(new RuntimeConstant(RuntimeConstantKind.STRING, "LOW", strType)), List.of())),
				0);

		var decision = new RuntimeDecision(10, 1, strType, List.of(), Optional.empty(), Optional.of(table), 0);
		var model = new RuntimeModel(List.of(input), List.of(decision), List.of(), List.of(10), 2);
		var runtime = new DmnRuntime();

		Map<Integer, Object> inputs = Map.of(0, new BigDecimal("150"));
		DmnEvaluationResult plain = runtime.evaluate(model, inputs);
		DmnTracedEvaluationResult traced = runtime.evaluateWithTrace(model, inputs);

		assertThat(traced.result().slotValues()).isEqualTo(plain.slotValues());
		assertThat(traced.result().decisionValue(10)).isEqualTo("HIGH");

		DmnDecisionTrace dt = traced.trace().decision(10).orElseThrow();
		assertThat(dt.overridden()).isFalse();
		assertThat(dt.hitPolicy()).contains(RuntimeHitPolicy.FIRST);
		assertThat(dt.matchedRuleIndices()).containsExactly(0, 1, 2);
		assertThat(dt.selectedRuleIndices()).containsExactly(0);
		assertThat(dt.usedDefaultOutput()).isFalse();
		assertThat(dt.evaluatedSlots()).containsExactly(0);
	}

	@Test
	void priorityHitPolicyRecordsWinningRuleAndDefaultOutputWhenNoRuleMatches() {
		var numType = RuntimeType.scalar(RuntimeTypeKind.NUMBER);
		var strType = RuntimeType.scalar(RuntimeTypeKind.STRING);
		var input = new RuntimeInput(0, 0, numType);

		var allowedValues = new RuntimeUnaryTests(false, false,
				List.of(new RuntimeComparisonUnaryTest(RuntimeUnaryTestOperator.EQUAL,
						new RuntimeConstant(RuntimeConstantKind.STRING, "URGENT", strType)),
						new RuntimeComparisonUnaryTest(RuntimeUnaryTestOperator.EQUAL,
								new RuntimeConstant(RuntimeConstantKind.STRING, "NORMAL", strType))));

		var table = new RuntimeDecisionTable(RuntimeHitPolicy.PRIORITY, Optional.empty(),
				List.of(new RuntimeDecisionTableInput(new RuntimeValueReference(0, numType), Optional.empty(),
						numType)),
				List.of(new RuntimeDecisionTableOutput(Optional.of("Level"), strType, Optional.of(allowedValues),
						Optional.of(new RuntimeConstant(RuntimeConstantKind.STRING, "NONE", strType)))),
				List.of(new RuntimeDecisionTableRule(0,
						List.of(new RuntimeUnaryTests(false, false,
								List.of(new RuntimeComparisonUnaryTest(RuntimeUnaryTestOperator.GREATER_EQUAL,
										new RuntimeConstant(RuntimeConstantKind.NUMBER, "10", numType))))),
						List.of(new RuntimeConstant(RuntimeConstantKind.STRING, "NORMAL", strType)), List.of()),
						new RuntimeDecisionTableRule(1,
								List.of(new RuntimeUnaryTests(false, false,
										List.of(new RuntimeComparisonUnaryTest(RuntimeUnaryTestOperator.GREATER_EQUAL,
												new RuntimeConstant(RuntimeConstantKind.NUMBER, "50", numType))))),
								List.of(new RuntimeConstant(RuntimeConstantKind.STRING, "URGENT", strType)),
								List.of())),
				0);

		var decision = new RuntimeDecision(20, 1, strType, List.of(), Optional.empty(), Optional.of(table), 0);
		var model = new RuntimeModel(List.of(input), List.of(decision), List.of(), List.of(20), 2);
		var runtime = new DmnRuntime();

		DmnTracedEvaluationResult priorityHit = runtime.evaluateWithTrace(model, Map.of(0, new BigDecimal("60")));
		assertThat(priorityHit.result().decisionValue(20)).isEqualTo("URGENT");
		DmnDecisionTrace hitTrace = priorityHit.trace().decision(20).orElseThrow();
		assertThat(hitTrace.matchedRuleIndices()).containsExactly(0, 1);
		assertThat(hitTrace.selectedRuleIndices()).containsExactly(1);
		assertThat(hitTrace.usedDefaultOutput()).isFalse();

		DmnTracedEvaluationResult defaultHit = runtime.evaluateWithTrace(model, Map.of(0, new BigDecimal("1")));
		assertThat(defaultHit.result().decisionValue(20)).isEqualTo("NONE");
		DmnDecisionTrace defTrace = defaultHit.trace().decision(20).orElseThrow();
		assertThat(defTrace.matchedRuleIndices()).isEmpty();
		assertThat(defTrace.selectedRuleIndices()).isEmpty();
		assertThat(defTrace.usedDefaultOutput()).isTrue();
	}

	@Test
	void dynamicDependenciesTrackOnlyEvaluatedBranchAndOverriddenDecisions() {
		var boolType = RuntimeType.scalar(RuntimeTypeKind.BOOLEAN);
		var strType = RuntimeType.scalar(RuntimeTypeKind.STRING);
		var flagInput = new RuntimeInput(0, 0, boolType);

		var branchA = new RuntimeDecision(1, 1, strType, List.of(),
				Optional.of(new RuntimeConstant(RuntimeConstantKind.STRING, "FROM_A", strType)), Optional.empty(), 0);
		var branchB = new RuntimeDecision(2, 2, strType, List.of(),
				Optional.of(new RuntimeConstant(RuntimeConstantKind.STRING, "FROM_B", strType)), Optional.empty(), 0);
		var selector = new RuntimeDecision(3, 3, strType, List.of(1, 2),
				Optional.of(new RuntimeConditionalExpression(new RuntimeValueReference(0, boolType),
						new RuntimeValueReference(1, strType), new RuntimeValueReference(2, strType), strType)),
				Optional.empty(), 0);

		var model = new RuntimeModel(List.of(flagInput), List.of(branchA, branchB, selector), List.of(),
				List.of(1, 2, 3), 4);
		var runtime = new DmnRuntime();

		DmnTracedEvaluationResult trueRes = runtime.evaluateWithTrace(model, Map.of(0, Boolean.TRUE));
		assertThat(trueRes.result().decisionValue(3)).isEqualTo("FROM_A");
		assertThat(trueRes.trace().decision(3).orElseThrow().evaluatedDependencyIds()).containsExactly(1);

		DmnTracedEvaluationResult falseRes = runtime.evaluateWithTrace(model, Map.of(0, Boolean.FALSE));
		assertThat(falseRes.result().decisionValue(3)).isEqualTo("FROM_B");
		assertThat(falseRes.trace().decision(3).orElseThrow().evaluatedDependencyIds()).containsExactly(2);

		DmnTracedEvaluationResult overrideRes = runtime.evaluateWithTrace(model,
				Map.of(0, Boolean.TRUE, 3, "OVERRIDDEN"));
		assertThat(overrideRes.result().decisionValue(3)).isEqualTo("OVERRIDDEN");
		DmnDecisionTrace ovTrace = overrideRes.trace().decision(3).orElseThrow();
		assertThat(ovTrace.overridden()).isTrue();
		assertThat(ovTrace.evaluatedDependencyIds()).isEmpty();
	}
}
