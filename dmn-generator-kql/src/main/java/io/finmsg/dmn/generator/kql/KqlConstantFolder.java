package io.finmsg.dmn.generator.kql;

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
 * Compile-time constant-subgraph folder for pure native Microsoft KQL emission
 * (analogous to {@code FlinkSqlConstantFolder}).
 *
 * <p>
 * When a decision has zero transitive dependency on any runtime
 * {@link RuntimeInput} slot (and does not invoke non-deterministic clock
 * built-ins {@code now()}/{@code today()}), its deterministic FEEL value is
 * evaluated once at KQL generation time and emitted as a pure native KQL
 * literal with zero UDFs.
 */
final class KqlConstantFolder {

	private final RuntimeModel model;
	private final Set<Integer> inputSlots;
	private final Map<Integer, RuntimeDecision> decisionsById;
	private final Map<Integer, RuntimeDecision> decisionsBySlot;
	private final Map<Integer, RuntimeBkm> bkmsBySlot;
	private final ExternalJavaPolicy policy;
	private DmnEvaluationResult cachedConstEval;
	private boolean constEvalAttempted;

	KqlConstantFolder(RuntimeModel model, ExternalJavaPolicy policy) {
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
		return !dependsOnInputOrClock(decision, new HashSet<>());
	}

	Optional<String> tryFoldDecisionToKql(RuntimeDecision decision) {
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
		return Optional.of(KqlNativeCodec.toKqlLiteral(value, decision.type()));
	}

	private boolean dependsOnInputOrClock(RuntimeDecision decision, Set<Integer> visited) {
		if (!visited.add(decision.id())) {
			return false;
		}
		for (Integer depId : decision.dependencies()) {
			RuntimeDecision dep = decisionsById.get(depId);
			if (dep != null && dependsOnInputOrClock(dep, visited)) {
				return true;
			}
		}
		if (decision.expression().isPresent() && exprDependsOnInputOrClock(decision.expression().get(), visited)) {
			return true;
		}
		if (decision.decisionTable().isPresent()) {
			RuntimeDecisionTable dt = decision.decisionTable().get();
			for (RuntimeDecisionTableInput in : dt.inputs()) {
				if (exprDependsOnInputOrClock(in.expression(), visited)) {
					return true;
				}
			}
			for (RuntimeDecisionTableRule rule : dt.rules()) {
				for (RuntimeUnaryTests ut : rule.inputEntries()) {
					if (unaryTestsDependOnInputOrClock(ut, visited)) {
						return true;
					}
				}
				for (RuntimeExpression out : rule.outputEntries()) {
					if (exprDependsOnInputOrClock(out, visited)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private boolean unaryTestsDependOnInputOrClock(RuntimeUnaryTests ut, Set<Integer> visited) {
		for (RuntimeUnaryTest t : ut.tests()) {
			if (t instanceof RuntimeComparisonUnaryTest c && exprDependsOnInputOrClock(c.endpoint(), visited)) {
				return true;
			}
			if (t instanceof RuntimeRangeUnaryTest r && exprDependsOnInputOrClock(r.range(), visited)) {
				return true;
			}
			if (t instanceof RuntimeExpressionUnaryTest e && exprDependsOnInputOrClock(e.expression(), visited)) {
				return true;
			}
		}
		return false;
	}

	private boolean exprDependsOnInputOrClock(RuntimeExpression expr, Set<Integer> visited) {
		if (expr == null || expr instanceof RuntimeConstant || expr instanceof RuntimeLocalReference) {
			return false;
		}
		if (expr instanceof RuntimeValueReference ref) {
			if (inputSlots.contains(ref.sourceSlot())) {
				return true;
			}
			RuntimeDecision dep = decisionsBySlot.get(ref.sourceSlot());
			if (dep != null) {
				return dependsOnInputOrClock(dep, visited);
			}
			RuntimeBkm bkm = bkmsBySlot.get(ref.sourceSlot());
			if (bkm != null && bkm.function().isPresent() && bkm.function().get().body().isPresent()) {
				if (!visited.add(-100000 - bkm.id())) {
					return true;
				}
				return exprDependsOnInputOrClock(bkm.function().get().body().get(), visited);
			}
			return false;
		}
		if (expr instanceof RuntimeUnaryExpression u) {
			return exprDependsOnInputOrClock(u.operand(), visited);
		}
		if (expr instanceof RuntimeBinaryExpression b) {
			return exprDependsOnInputOrClock(b.left(), visited) || exprDependsOnInputOrClock(b.right(), visited);
		}
		if (expr instanceof RuntimeConditionalExpression iff) {
			return exprDependsOnInputOrClock(iff.condition(), visited)
					|| exprDependsOnInputOrClock(iff.thenExpression(), visited)
					|| exprDependsOnInputOrClock(iff.elseExpression(), visited);
		}
		if (expr instanceof RuntimeBetweenExpression bw) {
			return exprDependsOnInputOrClock(bw.value(), visited) || exprDependsOnInputOrClock(bw.lower(), visited)
					|| exprDependsOnInputOrClock(bw.upper(), visited);
		}
		if (expr instanceof RuntimeInExpression in) {
			return exprDependsOnInputOrClock(in.value(), visited)
					|| unaryTestsDependOnInputOrClock(in.tests(), visited);
		}
		if (expr instanceof RuntimeRangeExpression r) {
			return r.lower().map(e -> exprDependsOnInputOrClock(e, visited)).orElse(false)
					|| r.upper().map(e -> exprDependsOnInputOrClock(e, visited)).orElse(false);
		}
		if (expr instanceof RuntimeContextExpression ctx) {
			return ctx.entries().stream().anyMatch(e -> exprDependsOnInputOrClock(e.expression(), visited));
		}
		if (expr instanceof RuntimePathExpression p) {
			return exprDependsOnInputOrClock(p.source(), visited);
		}
		if (expr instanceof RuntimeDescendantExpression d) {
			return exprDependsOnInputOrClock(d.source(), visited);
		}
		if (expr instanceof RuntimeListExpression list) {
			return list.elements().stream().anyMatch(e -> exprDependsOnInputOrClock(e, visited));
		}
		if (expr instanceof RuntimeFilterExpression f) {
			return exprDependsOnInputOrClock(f.source(), visited) || exprDependsOnInputOrClock(f.filter(), visited);
		}
		if (expr instanceof RuntimeForExpression f) {
			return f.iterations().stream()
					.anyMatch(it -> exprDependsOnInputOrClock(it.source(), visited)
							|| it.end().map(e -> exprDependsOnInputOrClock(e, visited)).orElse(false))
					|| exprDependsOnInputOrClock(f.result(), visited);
		}
		if (expr instanceof RuntimeQuantifiedExpression q) {
			return q.bindings().stream().anyMatch(b -> exprDependsOnInputOrClock(b.source(), visited))
					|| exprDependsOnInputOrClock(q.satisfies(), visited);
		}
		if (expr instanceof RuntimeRelationExpression rel) {
			return rel.rows().stream().flatMap(java.util.Collection::stream)
					.anyMatch(e -> exprDependsOnInputOrClock(e, visited));
		}
		if (expr instanceof RuntimeFunctionCall call) {
			String fn = call.function().trim().toLowerCase(java.util.Locale.ROOT);
			if ("now".equals(fn) || "today".equals(fn)) {
				return true;
			}
			return call.arguments().stream().anyMatch(a -> exprDependsOnInputOrClock(a, visited));
		}
		if (expr instanceof RuntimeInvocationExpression inv) {
			if (inv.function().isPresent()) {
				String fn = inv.function().get().trim().toLowerCase(java.util.Locale.ROOT);
				if ("now".equals(fn) || "today".equals(fn)) {
					return true;
				}
			}
			return inv.target().map(t -> exprDependsOnInputOrClock(t, visited)).orElse(false)
					|| inv.positionalArguments().stream().anyMatch(a -> exprDependsOnInputOrClock(a, visited))
					|| inv.namedArguments().stream()
							.anyMatch(na -> exprDependsOnInputOrClock(na.expression(), visited));
		}
		if (expr instanceof RuntimeInstanceOfExpression iof) {
			return exprDependsOnInputOrClock(iof.expression(), visited);
		}
		if (expr instanceof RuntimeFunctionDefinition fn) {
			return fn.body().map(b -> exprDependsOnInputOrClock(b, visited)).orElse(false);
		}
		return false;
	}
}
