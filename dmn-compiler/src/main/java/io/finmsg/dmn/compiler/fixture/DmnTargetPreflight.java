package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.ir.*;
import java.util.*;

/**
 * Target-capability preflight checker ({@code R16-17}).
 *
 * <p>
 * Inspects a compiled model against a pinned target profile ({@code java},
 * {@code rust}, {@code wasm}, {@code sparksql}, {@code flinksql}, {@code kql},
 * {@code dmnir}) and reports non-blocking preflight warnings before CI runs.
 */
public final class DmnTargetPreflight {

	public static final Set<String> SUPPORTED_TARGETS = Set.of("java", "rust", "wasm", "sparksql", "flinksql", "kql",
			"dmnir");

	public record PreflightWarning(String code, String target, String decisionName, String message) {
	}

	public record PreflightReport(String target, boolean compatible, List<PreflightWarning> warnings) {
	}

	private DmnTargetPreflight() {
	}

	public static PreflightReport check(DmnCompiledModel model, String rawTarget) {
		Objects.requireNonNull(model, "model");
		String target = rawTarget == null ? "" : rawTarget.trim().toLowerCase(Locale.ROOT);
		if (!SUPPORTED_TARGETS.contains(target)) {
			throw new UnsupportedOperationException(
					"Unsupported target profile '" + rawTarget + "' (supported: " + SUPPORTED_TARGETS + ")");
		}
		List<PreflightWarning> warnings = new ArrayList<>();
		RuntimeModel rt = model.optimizedModel().model();
		boolean nonJvmTarget = target.equals("rust") || target.equals("wasm") || target.equals("sparksql")
				|| target.equals("flinksql") || target.equals("kql");

		if (nonJvmTarget) {
			for (RuntimeBkm bkm : rt.businessKnowledgeModels()) {
				if (bkm.functionKind() == RuntimeFunctionKind.JAVA) {
					warnings.add(new PreflightWarning("PREFLIGHT_EXTERNAL_JAVA_UNSUPPORTED", target, "bkm#" + bkm.id(),
							"External Java BKM (id=" + bkm.id() + ") is not natively supported on target '" + target
									+ "'."));
				}
			}
			for (RuntimeDecision dec : rt.decisions()) {
				if (dec.expression().isPresent() && containsExternalJava(dec.expression().get())) {
					String decName = decisionNameFor(model, dec.resultSlot());
					warnings.add(new PreflightWarning("PREFLIGHT_EXTERNAL_JAVA_UNSUPPORTED", target, decName,
							"Decision '" + decName + "' references an external Java function unsupported on target '"
									+ target + "'."));
				}
			}
		}

		if (target.equals("wasm") || target.equals("rust") || target.equals("kql")) {
			for (var e : model.inputTypes().entrySet()) {
				if (e.getValue().kind() == RuntimeTypeKind.FUNCTION) {
					warnings.add(new PreflightWarning("PREFLIGHT_FUNCTION_INPUT_UNSUPPORTED", target, e.getKey(),
							"Higher-order function input '" + e.getKey() + "' is not supported for target '" + target
									+ "'."));
				}
			}
		}

		if (target.equals("kql")) {
			for (RuntimeBkm bkm : rt.businessKnowledgeModels()) {
				if (bkm.function().isPresent() && isSelfRecursiveBkm(bkm)) {
					warnings.add(new PreflightWarning("PREFLIGHT_RECURSIVE_BKM_UNSUPPORTED", target, "bkm#" + bkm.id(),
							"Recursive BKM (id=" + bkm.id() + ") is not supported in Microsoft KQL."));
				}
			}
		}

		return new PreflightReport(target, warnings.isEmpty(), List.copyOf(warnings));
	}

	private static boolean isSelfRecursiveBkm(RuntimeBkm bkm) {
		return bkm.function().flatMap(RuntimeFunctionDefinition::body)
				.map(body -> referencesSlotInInvocation(body, bkm.resultSlot())).orElse(false);
	}

	private static boolean referencesSlotInInvocation(RuntimeExpression expr, int targetSlot) {
		if (expr == null) {
			return false;
		}
		if (expr instanceof RuntimeInvocationExpression inv) {
			if (inv.target().isPresent() && inv.target().get() instanceof RuntimeValueReference ref
					&& ref.sourceSlot() == targetSlot) {
				return true;
			}
			for (RuntimeExpression arg : inv.positionalArguments()) {
				if (referencesSlotInInvocation(arg, targetSlot)) {
					return true;
				}
			}
			for (RuntimeNamedArgument na : inv.namedArguments()) {
				if (referencesSlotInInvocation(na.expression(), targetSlot)) {
					return true;
				}
			}
			return false;
		}
		if (expr instanceof RuntimeUnaryExpression u) {
			return referencesSlotInInvocation(u.operand(), targetSlot);
		}
		if (expr instanceof RuntimeBinaryExpression b) {
			return referencesSlotInInvocation(b.left(), targetSlot)
					|| referencesSlotInInvocation(b.right(), targetSlot);
		}
		if (expr instanceof RuntimeConditionalExpression iff) {
			return referencesSlotInInvocation(iff.condition(), targetSlot)
					|| referencesSlotInInvocation(iff.thenExpression(), targetSlot)
					|| referencesSlotInInvocation(iff.elseExpression(), targetSlot);
		}
		if (expr instanceof RuntimeContextExpression ctx) {
			for (var entry : ctx.entries()) {
				if (referencesSlotInInvocation(entry.expression(), targetSlot)) {
					return true;
				}
			}
		}
		if (expr instanceof RuntimeListExpression list) {
			for (var el : list.elements()) {
				if (referencesSlotInInvocation(el, targetSlot)) {
					return true;
				}
			}
		}
		if (expr instanceof RuntimeFunctionCall call) {
			for (var arg : call.arguments()) {
				if (referencesSlotInInvocation(arg, targetSlot)) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean containsExternalJava(RuntimeExpression expr) {
		if (expr == null) {
			return false;
		}
		if (expr instanceof RuntimeFunctionDefinition fn) {
			return fn.external() || fn.body().map(DmnTargetPreflight::containsExternalJava).orElse(false);
		}
		if (expr instanceof RuntimeUnaryExpression u) {
			return containsExternalJava(u.operand());
		}
		if (expr instanceof RuntimeBinaryExpression b) {
			return containsExternalJava(b.left()) || containsExternalJava(b.right());
		}
		if (expr instanceof RuntimeConditionalExpression iff) {
			return containsExternalJava(iff.condition()) || containsExternalJava(iff.thenExpression())
					|| containsExternalJava(iff.elseExpression());
		}
		if (expr instanceof RuntimeContextExpression ctx) {
			for (var entry : ctx.entries()) {
				if (containsExternalJava(entry.expression())) {
					return true;
				}
			}
		}
		if (expr instanceof RuntimeListExpression list) {
			for (var el : list.elements()) {
				if (containsExternalJava(el)) {
					return true;
				}
			}
		}
		return false;
	}

	private static String decisionNameFor(DmnCompiledModel model, int slotIndex) {
		for (var e : model.decisionSlots().entrySet()) {
			if (e.getValue() == slotIndex) {
				return e.getKey();
			}
		}
		return "slot#" + slotIndex;
	}
}
