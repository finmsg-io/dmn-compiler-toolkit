package io.finmsg.dmn.generator.duckdb;

import io.finmsg.dmn.ir.*;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import java.util.*;

/**
 * Compile-time constant-subgraph folder for pure native DuckDB SQL emission
 * (matching {@code KqlConstantFolder} / {@code FlinkSqlConstantFolder}).
 */
final class DuckDbConstantFolder {

	private final RuntimeModel model;
	private final Set<Integer> inputSlots;
	private final Map<Integer, RuntimeDecision> decisionsById;
	private final Map<Integer, RuntimeDecision> decisionsBySlot;
	private final Map<Integer, RuntimeBkm> bkmsBySlot;
	private final ExternalJavaPolicy policy;
	private final String decimalType;
	private DmnEvaluationResult cachedConstEval;
	private boolean constEvalAttempted;

	DuckDbConstantFolder(RuntimeModel model, ExternalJavaPolicy policy, String decimalType) {
		this.model = model;
		this.policy = policy;
		this.decimalType = decimalType;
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

	Optional<String> tryFoldDecisionToSql(RuntimeDecision decision) {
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
		return Optional.of(DuckDbNativeCodec.toDuckDbLiteral(value, decision.type(), decimalType));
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
			} else if (t instanceof RuntimeExpressionUnaryTest e
					&& exprDependsOnInputOrClock(e.expression(), visited)) {
				return true;
			} else if (t instanceof RuntimeRangeUnaryTest r) {
				if (r.range().lower().isPresent() && exprDependsOnInputOrClock(r.range().lower().get(), visited)) {
					return true;
				}
				if (r.range().upper().isPresent() && exprDependsOnInputOrClock(r.range().upper().get(), visited)) {
					return true;
				}
			}
		}
		return false;
	}

	private boolean exprDependsOnInputOrClock(RuntimeExpression expr, Set<Integer> visited) {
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
		if (expr instanceof RuntimeConditionalExpression c) {
			return exprDependsOnInputOrClock(c.condition(), visited)
					|| exprDependsOnInputOrClock(c.thenExpression(), visited)
					|| exprDependsOnInputOrClock(c.elseExpression(), visited);
		}
		if (expr instanceof RuntimeBetweenExpression bt) {
			return exprDependsOnInputOrClock(bt.value(), visited) || exprDependsOnInputOrClock(bt.lower(), visited)
					|| exprDependsOnInputOrClock(bt.upper(), visited);
		}
		if (expr instanceof RuntimeInExpression in) {
			return exprDependsOnInputOrClock(in.value(), visited)
					|| unaryTestsDependOnInputOrClock(in.tests(), visited);
		}
		if (expr instanceof RuntimeListExpression l) {
			for (RuntimeExpression el : l.elements()) {
				if (exprDependsOnInputOrClock(el, visited)) {
					return true;
				}
			}
			return false;
		}
		if (expr instanceof RuntimeContextExpression ctx) {
			for (RuntimeContextEntry e : ctx.entries()) {
				if (exprDependsOnInputOrClock(e.expression(), visited)) {
					return true;
				}
			}
			return false;
		}
		if (expr instanceof RuntimePathExpression p) {
			return exprDependsOnInputOrClock(p.source(), visited);
		}
		if (expr instanceof RuntimeDescendantExpression d) {
			return exprDependsOnInputOrClock(d.source(), visited);
		}
		if (expr instanceof RuntimeFilterExpression f) {
			return exprDependsOnInputOrClock(f.source(), visited) || exprDependsOnInputOrClock(f.filter(), visited);
		}
		if (expr instanceof RuntimeForExpression fe) {
			for (RuntimeIteration it : fe.iterations()) {
				if (exprDependsOnInputOrClock(it.source(), visited)) {
					return true;
				}
				if (it.end().isPresent() && exprDependsOnInputOrClock(it.end().get(), visited)) {
					return true;
				}
			}
			return exprDependsOnInputOrClock(fe.result(), visited);
		}
		if (expr instanceof RuntimeQuantifiedExpression qe) {
			for (RuntimeQuantifiedBinding b : qe.bindings()) {
				if (exprDependsOnInputOrClock(b.source(), visited)) {
					return true;
				}
			}
			return exprDependsOnInputOrClock(qe.satisfies(), visited);
		}
		if (expr instanceof RuntimeFunctionCall fc) {
			String fn = fc.function().trim().toLowerCase(Locale.ROOT);
			if ("now".equals(fn) || "today".equals(fn)) {
				return true;
			}
			for (RuntimeExpression a : fc.arguments()) {
				if (exprDependsOnInputOrClock(a, visited)) {
					return true;
				}
			}
			return false;
		}
		if (expr instanceof RuntimeInvocationExpression inv) {
			if (inv.target().isPresent() && exprDependsOnInputOrClock(inv.target().get(), visited)) {
				return true;
			}
			for (RuntimeExpression a : inv.positionalArguments()) {
				if (exprDependsOnInputOrClock(a, visited)) {
					return true;
				}
			}
			for (RuntimeNamedArgument a : inv.namedArguments()) {
				if (exprDependsOnInputOrClock(a.expression(), visited)) {
					return true;
				}
			}
			return false;
		}
		if (expr instanceof RuntimeFunctionDefinition fn) {
			return fn.body().isPresent() && exprDependsOnInputOrClock(fn.body().get(), visited);
		}
		if (expr instanceof RuntimeInstanceOfExpression iof) {
			return exprDependsOnInputOrClock(iof.expression(), visited);
		}
		if (expr instanceof RuntimeRelationExpression rel) {
			for (List<RuntimeExpression> row : rel.rows()) {
				for (RuntimeExpression cell : row) {
					if (exprDependsOnInputOrClock(cell, visited)) {
						return true;
					}
				}
			}
			return false;
		}
		return false;
	}
}
