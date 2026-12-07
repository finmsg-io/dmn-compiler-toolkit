package io.finmsg.dmn.generator.flinksql;

import io.finmsg.dmn.ir.*;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Compile-time constant-subgraph folder for pure native Apache Flink SQL
 * emission (analogous to {@code SparkSqlLiteralBuiltinProof} /
 * {@code SparkSqlStaticFunctionLowerer}).
 *
 * <p>
 * When a decision has zero transitive dependency on any runtime
 * {@link RuntimeInput} slot, its deterministic FEEL value is evaluated once at
 * SQL generation time (respecting {@link ExternalJavaPolicy}) and emitted as a
 * pure native Flink SQL literal with zero UDFs.
 */
final class FlinkSqlConstantFolder {

	private final RuntimeModel model;
	private final Set<Integer> inputSlots;
	private final Map<Integer, RuntimeDecision> decisionsById;
	private final Map<Integer, RuntimeDecision> decisionsBySlot;
	private final Map<Integer, RuntimeBkm> bkmsBySlot;
	private final ExternalJavaPolicy policy;
	private DmnEvaluationResult cachedConstEval;
	private boolean constEvalAttempted;

	FlinkSqlConstantFolder(RuntimeModel model, ExternalJavaPolicy policy) {
		this.model = model;
		this.policy = policy;
		this.inputSlots = new HashSet<>();
		for (RuntimeInput in : model.inputs()) {
			inputSlots.add(in.valueSlot());
		}
		this.decisionsById = new HashMap<>();
		this.decisionsBySlot = new HashMap<>();
		for (RuntimeDecision d : model.decisions()) {
			decisionsById.put(d.id(), d);
			decisionsBySlot.put(d.resultSlot(), d);
		}
		this.bkmsBySlot = new HashMap<>();
		for (RuntimeBkm b : model.businessKnowledgeModels()) {
			bkmsBySlot.put(b.resultSlot(), b);
		}
	}

	boolean isInputFree(RuntimeDecision decision) {
		return !dependsOnInput(decision, new HashSet<>());
	}

	Optional<String> tryFoldDecisionToSql(RuntimeDecision decision, DmnFlinkSqlGeneratorOptions options) {
		if (!isInputFree(decision)) {
			return Optional.empty();
		}
		if (!constEvalAttempted) {
			constEvalAttempted = true;
			try {
				Map<Integer, Object> emptyInputs = new HashMap<>();
				for (Integer slot : inputSlots) {
					emptyInputs.put(slot, null);
				}
				cachedConstEval = new DmnRuntime(policy).evaluate(model, emptyInputs);
			} catch (Exception ex) {
				cachedConstEval = null;
			}
		}
		if (cachedConstEval == null) {
			return Optional.empty();
		}
		Object value = cachedConstEval.value(decision.resultSlot());
		return Optional.of(FlinkSqlNativeCodec.toSqlLiteral(value, decision.type(), options));
	}

	private boolean dependsOnInput(RuntimeDecision decision, Set<Integer> visited) {
		if (!visited.add(decision.id())) {
			return false;
		}
		for (Integer depId : decision.dependencies()) {
			RuntimeDecision dep = decisionsById.get(depId);
			if (dep != null && dependsOnInput(dep, visited)) {
				return true;
			}
		}
		if (decision.expression().isPresent() && exprDependsOnInput(decision.expression().get(), visited)) {
			return true;
		}
		if (decision.decisionTable().isPresent()) {
			RuntimeDecisionTable dt = decision.decisionTable().get();
			for (RuntimeDecisionTableInput in : dt.inputs()) {
				if (exprDependsOnInput(in.expression(), visited)) {
					return true;
				}
			}
			for (RuntimeDecisionTableRule rule : dt.rules()) {
				for (RuntimeUnaryTests ut : rule.inputEntries()) {
					if (unaryTestsDependOnInput(ut, visited)) {
						return true;
					}
				}
				for (RuntimeExpression out : rule.outputEntries()) {
					if (exprDependsOnInput(out, visited)) {
						return true;
					}
				}
			}
			for (RuntimeDecisionTableOutput out : dt.outputs()) {
				if (out.defaultValue().isPresent() && exprDependsOnInput(out.defaultValue().get(), visited)) {
					return true;
				}
			}
		}
		return false;
	}

	private boolean unaryTestsDependOnInput(RuntimeUnaryTests tests, Set<Integer> visited) {
		for (RuntimeUnaryTest t : tests.tests()) {
			if (t instanceof RuntimeComparisonUnaryTest cmp && exprDependsOnInput(cmp.endpoint(), visited)) {
				return true;
			}
			if (t instanceof RuntimeRangeUnaryTest rng && exprDependsOnInput(rng.range(), visited)) {
				return true;
			}
			if (t instanceof RuntimeExpressionUnaryTest et && exprDependsOnInput(et.expression(), visited)) {
				return true;
			}
		}
		return false;
	}

	private boolean exprDependsOnInput(RuntimeExpression expr, Set<Integer> visited) {
		if (expr instanceof RuntimeConstant || expr instanceof RuntimeLocalReference) {
			return false;
		}
		if (expr instanceof RuntimeValueReference ref) {
			if (inputSlots.contains(ref.sourceSlot())) {
				return true;
			}
			RuntimeDecision dec = decisionsBySlot.get(ref.sourceSlot());
			if (dec != null) {
				return dependsOnInput(dec, visited);
			}
			RuntimeBkm bkm = bkmsBySlot.get(ref.sourceSlot());
			if (bkm != null && bkm.function().isPresent() && bkm.function().get().body().isPresent()) {
				return exprDependsOnInput(bkm.function().get().body().get(), visited);
			}
			return false;
		}
		if (expr instanceof RuntimeUnaryExpression u) {
			return exprDependsOnInput(u.operand(), visited);
		}
		if (expr instanceof RuntimeBinaryExpression b) {
			return exprDependsOnInput(b.left(), visited) || exprDependsOnInput(b.right(), visited);
		}
		if (expr instanceof RuntimeConditionalExpression c) {
			return exprDependsOnInput(c.condition(), visited) || exprDependsOnInput(c.thenExpression(), visited)
					|| exprDependsOnInput(c.elseExpression(), visited);
		}
		if (expr instanceof RuntimePathExpression p) {
			return exprDependsOnInput(p.source(), visited);
		}
		if (expr instanceof RuntimeBetweenExpression bw) {
			return exprDependsOnInput(bw.value(), visited) || exprDependsOnInput(bw.lower(), visited)
					|| exprDependsOnInput(bw.upper(), visited);
		}
		if (expr instanceof RuntimeInExpression in) {
			return exprDependsOnInput(in.value(), visited) || unaryTestsDependOnInput(in.tests(), visited);
		}
		if (expr instanceof RuntimeFunctionCall fc) {
			if (fc.function().equalsIgnoreCase("now") || fc.function().equalsIgnoreCase("today")) {
				return true; // non-constant temporal clock
			}
			return fc.arguments().stream().anyMatch(a -> exprDependsOnInput(a, visited));
		}
		if (expr instanceof RuntimeListExpression l) {
			return l.elements().stream().anyMatch(e -> exprDependsOnInput(e, visited));
		}
		if (expr instanceof RuntimeContextExpression ctx) {
			return ctx.entries().stream().anyMatch(e -> exprDependsOnInput(e.expression(), visited));
		}
		if (expr instanceof RuntimeRangeExpression r) {
			return (r.lower().isPresent() && exprDependsOnInput(r.lower().get(), visited))
					|| (r.upper().isPresent() && exprDependsOnInput(r.upper().get(), visited));
		}
		if (expr instanceof RuntimeInstanceOfExpression io) {
			return exprDependsOnInput(io.expression(), visited);
		}
		if (expr instanceof RuntimeFilterExpression f) {
			return exprDependsOnInput(f.source(), visited) || exprDependsOnInput(f.filter(), visited);
		}
		if (expr instanceof RuntimeForExpression fe) {
			return fe.iterations().stream()
					.anyMatch(it -> exprDependsOnInput(it.source(), visited)
							|| (it.end().isPresent() && exprDependsOnInput(it.end().get(), visited)))
					|| exprDependsOnInput(fe.result(), visited);
		}
		if (expr instanceof RuntimeQuantifiedExpression qe) {
			return qe.bindings().stream().anyMatch(b -> exprDependsOnInput(b.source(), visited))
					|| exprDependsOnInput(qe.satisfies(), visited);
		}
		if (expr instanceof RuntimeInvocationExpression inv) {
			if (inv.target().isPresent() && exprDependsOnInput(inv.target().get(), visited)) {
				return true;
			}
			if (inv.positionalArguments().stream().anyMatch(a -> exprDependsOnInput(a, visited))) {
				return true;
			}
			return inv.namedArguments().stream().anyMatch(a -> exprDependsOnInput(a.expression(), visited));
		}
		if (expr instanceof RuntimeFunctionDefinition fn) {
			return fn.body().isPresent() && exprDependsOnInput(fn.body().get(), visited);
		}
		if (expr instanceof RuntimeUnaryTestsExpression ute) {
			return unaryTestsDependOnInput(ute.tests(), visited);
		}
		if (expr instanceof RuntimeDescendantExpression desc) {
			return exprDependsOnInput(desc.source(), visited);
		}
		if (expr instanceof RuntimeRelationExpression rel) {
			return rel.rows().stream().flatMap(java.util.Collection::stream)
					.anyMatch(e -> exprDependsOnInput(e, visited));
		}
		return true;
	}
}
