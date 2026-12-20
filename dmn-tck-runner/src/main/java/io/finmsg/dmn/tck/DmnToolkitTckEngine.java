package io.finmsg.dmn.tck;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnSemanticModel;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.model.DrgElement;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Temporary name-to-slot adapter from TCK cases to the compiler and
 * interpreter.
 */
public final class DmnToolkitTckEngine {
	private final io.finmsg.dmn.runtime.ExternalJavaPolicy policy;
	public DmnToolkitTckEngine() {
		this(io.finmsg.dmn.runtime.ExternalJavaPolicy.denyAll());
	}
	public DmnToolkitTckEngine(io.finmsg.dmn.runtime.ExternalJavaPolicy policy) {
		this.policy = java.util.Objects.requireNonNull(policy);
	}
	public TckExecutionResult execute(Path modelPath, TckTestCase testCase) throws IOException {
		DmnSource source = new DmnSource(new DmnSourceId(modelPath.toAbsolutePath().normalize().toUri()),
				Files.readAllBytes(modelPath));
		return execute(source, testCase);
	}

	public TckExecutionResult execute(DmnSource source, TckTestCase testCase) {
		return execute(java.util.List.of(source), testCase);
	}

	public TckExecutionResult execute(java.util.List<DmnSource> sources, TckTestCase testCase) {
		if (sources.isEmpty()) {
			throw new IllegalArgumentException("No DMN sources provided");
		}
		DmnSource root = sources.get(0);
		io.finmsg.dmn.compiler.DmnModelResolver resolver = sources.size() > 1
				? new io.finmsg.dmn.compiler.InMemoryDmnModelResolver(sources.subList(1, sources.size()))
				: new io.finmsg.dmn.compiler.InMemoryDmnModelResolver(java.util.List.of());
		DmnCompilationResult compilation = new DmnCompiler().compile(root, resolver);
		if (!compilation.isSuccess()) {
			throw new TckExecutionException(
					"Compilation failed for TCK case " + testCase.id() + ": " + compilation.diagnostics());
		}
		return execute(compilation, testCase);
	}

	public static TckValue resolveInvocableParam(TckTestCase testCase, String paramName) {
		int hash = paramName.lastIndexOf('#');
		if (hash > 0) {
			String expectedNs = paramName.substring(0, hash);
			String localName = paramName.substring(hash + 1);
			for (TckTestCase.NamespacedInput ni : testCase.namespacedInputs()) {
				if (ni.namespace().isPresent() && expectedNs.equals(ni.namespace().get())
						&& localName.equals(ni.name())) {
					return ni.value();
				}
			}
			return null;
		}
		TckValue direct = testCase.inputs().get(paramName);
		if (direct != null) {
			return direct;
		}
		if (paramName.startsWith("p")) {
			int underscore = paramName.indexOf('_');
			if (underscore > 1) {
				try {
					int idx = Integer.parseInt(paramName.substring(1, underscore)) - 1;
					String localName = paramName.substring(underscore + 1);
					if (idx >= 0 && idx < testCase.namespacedInputs().size()
							&& localName.equals(testCase.namespacedInputs().get(idx).name())) {
						return testCase.namespacedInputs().get(idx).value();
					}
				} catch (NumberFormatException ignored) {
				}
			}
		}
		return null;
	}

	public TckExecutionResult execute(DmnCompilationResult compilation, TckTestCase testCase) {
		RuntimeNames names = runtimeNames(compilation);
		io.finmsg.dmn.ir.RuntimeModel model = compilation.optimizedRuntimeModel().orElseThrow().model();

		if (testCase.invocableName().isPresent()) {
			String invocableName = testCase.invocableName().get();
			Integer bkmSlot = names.bkmSlots().get(invocableName);
			if (bkmSlot == null) {
				throw new TckExecutionException(
						"Unknown invocable '" + invocableName + "' in TCK case " + testCase.id());
			}
			io.finmsg.dmn.ir.RuntimeBkm targetBkm = model.businessKnowledgeModels().stream()
					.filter(b -> b.resultSlot() == bkmSlot).findFirst().orElseThrow();
			io.finmsg.dmn.ir.RuntimeFunctionDefinition fn = targetBkm.function().orElseThrow();

			List<Object> posArgs = new ArrayList<>();
			boolean missingParam = false;
			for (io.finmsg.dmn.ir.RuntimeFunctionParameter param : fn.parameters()) {
				TckValue resolved = resolveInvocableParam(testCase, param.name());
				if (resolved != null) {
					posArgs.add(resolved.runtimeValue());
				} else {
					missingParam = true;
				}
			}

			Map<String, Object> actual = new LinkedHashMap<>();
			if (missingParam && !testCase.inputs().isEmpty()) {
				for (String exp : testCase.expectedResults().keySet()) {
					actual.put(exp, null);
				}
				return new TckExecutionResult(testCase.id(), actual);
			}
			if (testCase.inputs().isEmpty() && !fn.parameters().isEmpty()) {
				for (String exp : testCase.expectedResults().keySet()) {
					actual.put(exp, null);
				}
				return new TckExecutionResult(testCase.id(), actual);
			}

			Map<Integer, Object> inputs = new LinkedHashMap<>();
			model.inputs().forEach(input -> inputs.put(input.valueSlot(), null));
			names.inputSlots().forEach((name, slot) -> {
				if (testCase.inputs().containsKey(name)) {
					inputs.put(slot, testCase.inputs().get(name).runtimeValue());
				}
			});
			names.decisionSlots().forEach((name, slot) -> {
				if (testCase.inputs().containsKey(name)) {
					inputs.put(slot, testCase.inputs().get(name).runtimeValue());
				}
			});
			DmnEvaluationResult evaluation = new DmnRuntime(policy).evaluate(model, inputs);
			Object callableObj = evaluation.value(bkmSlot);
			Object result = null;
			try {
				if (callableObj instanceof io.finmsg.dmn.runtime.RuntimeContextValue) {
					result = callableObj;
				} else if (callableObj != null) {
					// Use reflection to invoke call(List, Map) on CallableValue
					java.lang.reflect.Method callMethod = callableObj.getClass().getMethod("call", List.class,
							Map.class);
					callMethod.setAccessible(true);
					result = callMethod.invoke(callableObj, posArgs, Map.of());
				}
			} catch (Throwable e) {
				result = null;
			}

			for (String name : testCase.expectedResults().keySet()) {
				if (result instanceof io.finmsg.dmn.runtime.RuntimeContextValue ctx) {
					actual.put(name, ctx.namedFields().get(name));
				} else if (result instanceof Map<?, ?> map) {
					actual.put(name, map.get(name));
				} else {
					actual.put(name, result);
				}
			}
			return new TckExecutionResult(testCase.id(), actual);
		}

		Map<Integer, Object> inputs = new LinkedHashMap<>();
		compilation.optimizedRuntimeModel().orElseThrow().model().inputs()
				.forEach(input -> inputs.put(input.valueSlot(), null));
		for (TckTestCase.NamespacedInput input : testCase.namespacedInputs()) {
			Integer slot = names.resolveInputSlot(input.namespace().orElse(null), input.name());
			if (slot != null) {
				inputs.put(slot, input.value().runtimeValue());
			}
		}
		DmnEvaluationResult evaluation = new DmnRuntime(policy)
				.evaluate(compilation.optimizedRuntimeModel().orElseThrow().model(), inputs);

		Map<String, Object> actual = new LinkedHashMap<>();
		testCase.expectedResults().keySet().forEach(name -> {
			int slot = names.requireDecisionSlot(null, name, testCase.id());
			actual.put(name, evaluation.value(slot));
		});
		return new TckExecutionResult(testCase.id(), actual);
	}

	private static RuntimeNames runtimeNames(DmnCompilationResult compilation) {
		String rootNamespace = compilation.semanticResult().model(compilation.rootId())
				.map(model -> model.identity().namespace()).orElse("");
		Map<String, Integer> inputs = new LinkedHashMap<>();
		Map<String, Integer> decisions = new LinkedHashMap<>();
		Map<String, Integer> bkms = new LinkedHashMap<>();
		Map<NamespacedName, Integer> nsInputs = new LinkedHashMap<>();
		Map<NamespacedName, Integer> nsDecisions = new LinkedHashMap<>();
		Map<NamespacedName, Integer> nsBkms = new LinkedHashMap<>();
		int slot = 0;
		for (DmnSemanticModel model : compilation.semanticResult().models()) {
			String ns = model.identity().namespace();
			boolean isRoot = ns.equals(rootNamespace);
			for (DrgElement element : model.model().getDrgElementsList()) {
				if (element.hasInputData()) {
					String name = element.getInputData().getNode().getName();
					nsInputs.put(new NamespacedName(ns, name), slot);
					putPreferringRoot(inputs, name, slot++, isRoot);
				} else if (element.hasDecision()) {
					String name = element.getDecision().getNode().getName();
					nsDecisions.put(new NamespacedName(ns, name), slot);
					putPreferringRoot(decisions, name, slot++, isRoot);
				} else if (element.hasBusinessKnowledgeModel()) {
					String name = element.getBusinessKnowledgeModel().getNode().getName();
					nsBkms.put(new NamespacedName(ns, name), slot);
					putPreferringRoot(bkms, name, slot++, isRoot);
				} else if (element.hasDecisionService()) {
					String name = element.getDecisionService().getNode().getName();
					nsBkms.put(new NamespacedName(ns, name), slot);
					nsDecisions.put(new NamespacedName(ns, name), slot);
					putPreferringRoot(bkms, name, slot, isRoot);
					putPreferringRoot(decisions, name, slot++, isRoot);
				}
			}
		}
		return new RuntimeNames(rootNamespace, inputs, decisions, bkms, nsInputs, nsDecisions, nsBkms);
	}

	private static void putPreferringRoot(Map<String, Integer> values, String name, int slot, boolean isRoot) {
		if (isRoot) {
			values.put(name, slot);
		} else {
			values.putIfAbsent(name, slot);
		}
	}

	private static int required(Map<String, Integer> values, String name, String kind, String caseId) {
		Integer slot = values.get(name);
		if (slot == null)
			throw new TckExecutionException("TCK case " + caseId + " references unknown " + kind + " '" + name + "'");
		return slot;
	}

	public static Map<String, Integer> getRuntimeInputSlots(DmnCompilationResult compilation) {
		return runtimeNames(compilation).inputSlots();
	}

	public static Map<String, Integer> getRuntimeDecisionSlots(DmnCompilationResult compilation) {
		return runtimeNames(compilation).decisionSlots();
	}

	public static Map<String, Integer> getRuntimeBkmSlots(DmnCompilationResult compilation) {
		return runtimeNames(compilation).bkmSlots();
	}

	public static RuntimeNames getRuntimeNames(DmnCompilationResult compilation) {
		return runtimeNames(compilation);
	}

	public record NamespacedName(String namespace, String name) {
	}

	public record RuntimeNames(String rootNamespace, Map<String, Integer> inputSlots,
			Map<String, Integer> decisionSlots, Map<String, Integer> bkmSlots,
			Map<NamespacedName, Integer> namespacedInputSlots, Map<NamespacedName, Integer> namespacedDecisionSlots,
			Map<NamespacedName, Integer> namespacedBkmSlots) {

		public Integer resolveInputSlot(String namespace, String name) {
			if (namespace != null && !namespace.isBlank()) {
				Integer slot = namespacedInputSlots.get(new NamespacedName(namespace, name));
				return slot != null ? slot : namespacedDecisionSlots.get(new NamespacedName(namespace, name));
			}
			Integer rootSlot = namespacedInputSlots.get(new NamespacedName(rootNamespace, name));
			if (rootSlot != null) {
				return rootSlot;
			}
			Integer inputSlot = inputSlots.get(name);
			if (inputSlot != null) {
				return inputSlot;
			}
			Integer rootDecisionSlot = namespacedDecisionSlots.get(new NamespacedName(rootNamespace, name));
			return rootDecisionSlot != null ? rootDecisionSlot : decisionSlots.get(name);
		}

		public int requireDecisionSlot(String namespace, String name, String caseId) {
			Integer slot = null;
			if (namespace != null && !namespace.isBlank()) {
				slot = namespacedDecisionSlots.get(new NamespacedName(namespace, name));
			} else {
				slot = namespacedDecisionSlots.get(new NamespacedName(rootNamespace, name));
				if (slot == null) {
					slot = decisionSlots.get(name);
				}
			}
			if (slot == null) {
				throw new TckExecutionException("TCK case " + caseId + " references unknown decision '" + name + "'");
			}
			return slot;
		}
	}
}
