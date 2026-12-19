package io.finmsg.dmn.grpc;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.ir.*;
import java.util.*;

/** Generates generic gRPC handlers backed by compiled Java decision engines. */
public class DmnGrpcGenerator {
	public DmnGrpcGeneratorResult generate(DmnCompilationResult compilation, String compiledEngineFqcn,
			DmnGrpcGeneratorOptions options) {
		Objects.requireNonNull(compilation, "compilation");
		Objects.requireNonNull(compiledEngineFqcn, "compiledEngineFqcn");
		Objects.requireNonNull(options, "options");
		var model = compilation.compiledModel().orElseThrow();
		String fqcn = options.packageName() + "." + options.serviceClassName();
		var sb = new StringBuilder("package " + options.packageName() + ";\n\n");
		sb.append("import io.finmsg.dmn.grpc.*;\nimport io.grpc.stub.StreamObserver;\nimport java.util.Map;\n\n");
		sb.append("public class ").append(options.serviceClassName())
				.append(" extends DmnEvaluationServiceGrpc.DmnEvaluationServiceImplBase {\n");
		sb.append("  private final ").append(compiledEngineFqcn).append(" engine;\n");
		sb.append("  public ").append(options.serviceClassName())
				.append("() { this(io.finmsg.dmn.runtime.ExternalJavaPolicy.denyAll()); }\n");
		sb.append("  public ").append(options.serviceClassName())
				.append("(io.finmsg.dmn.runtime.ExternalJavaPolicy policy) { this.engine = new ")
				.append(compiledEngineFqcn).append("(policy); }\n");
		String rootNs = compilation.semanticResult().model(compilation.rootId()).map(m -> m.identity().namespace())
				.orElse("");
		Map<String, Integer> bareInputSlots = new LinkedHashMap<>();
		Map<String, Integer> bareDecisionSlots = new LinkedHashMap<>();
		Map<String, Integer> qualifiedSlots = new LinkedHashMap<>();
		int elemSlot = 0;
		for (var semantic : compilation.semanticResult().models()) {
			String ns = semantic.identity().namespace();
			boolean isRoot = ns.equals(rootNs);
			for (var element : semantic.model().getDrgElementsList()) {
				if (element.hasInputData()) {
					String name = element.getInputData().getNode().getName();
					qualifiedSlots.put(ns + "#" + name, elemSlot);
					if (isRoot) {
						bareInputSlots.put(name, elemSlot);
					} else {
						bareInputSlots.putIfAbsent(name, elemSlot);
					}
					elemSlot++;
				} else if (element.hasDecision()) {
					String name = element.getDecision().getNode().getName();
					qualifiedSlots.put(ns + "#" + name, elemSlot);
					if (isRoot) {
						bareDecisionSlots.put(name, elemSlot);
					} else {
						bareDecisionSlots.putIfAbsent(name, elemSlot);
					}
					elemSlot++;
				} else if (element.hasBusinessKnowledgeModel() || element.hasDecisionService()) {
					if (element.hasDecisionService()) {
						String name = element.getDecisionService().getNode().getName();
						if (isRoot) {
							bareDecisionSlots.put(name, elemSlot);
						} else {
							bareDecisionSlots.putIfAbsent(name, elemSlot);
						}
					}
					elemSlot++;
				}
			}
		}
		Map<String, Integer> allInputLookup = new LinkedHashMap<>();
		allInputLookup.putAll(bareInputSlots);
		for (var dec : bareDecisionSlots.entrySet()) {
			allInputLookup.putIfAbsent(dec.getKey(), dec.getValue());
		}
		allInputLookup.putAll(qualifiedSlots);

		sb.append("  private static final Map<String, Integer> INPUT_SLOTS = buildInputSlots();\n");
		sb.append("  private static final Map<String, Integer> OUTPUT_SLOTS = buildOutputSlots();\n");
		emitChunkedSlotMap(sb, "buildInputSlots", "initInputSlots_", allInputLookup);
		emitChunkedSlotMap(sb, "buildOutputSlots", "initOutputSlots_", bareDecisionSlots);

		sb.append(
				"  @Override public void evaluate(DmnEvaluationRequest request, StreamObserver<DmnEvaluationResponse> observer) {\n");
		sb.append("    try {\n      Object[] slots = new Object[")
				.append(compilation.optimizedRuntimeModel().orElseThrow().model().valueSlotCount()).append("];\n");
		sb.append("      for (var entry : request.getInputsMap().entrySet()) {\n");
		sb.append("        Integer slot = INPUT_SLOTS.get(entry.getKey());\n");
		sb.append("        if (slot != null) slots[slot] = DmnGrpcValueConverter.toJavaObject(entry.getValue());\n");
		sb.append("      }\n");
		sb.append("      DmnEvaluationResponse.Builder response = DmnEvaluationResponse.newBuilder()")
				.append(".setModelNamespace(request.getModelNamespace()).setModelName(request.getModelName());\n");
		sb.append("      if (!request.getInvocableName().isEmpty()) {\n");
		for (var invocation : invocables(compilation).entrySet()) {
			emitInvocation(sb, invocation.getKey(), invocation.getValue());
		}
		sb.append(
				"        observer.onError(io.grpc.Status.NOT_FOUND.withDescription(\"Unknown invocable: \" + request.getInvocableName()).asRuntimeException()); return;\n      }\n");
		sb.append("      Object[] results = engine.evaluate(slots);\n");
		sb.append("      for (var output : OUTPUT_SLOTS.entrySet()) {\n");
		sb.append(
				"        response.putOutputs(output.getKey(), DmnGrpcValueConverter.toProtoValue(results[output.getValue()]));\n");
		sb.append("      }\n");
		sb.append("      observer.onNext(response.build()); observer.onCompleted();\n")
				.append("    } catch (Exception failure) {\n")
				.append("      observer.onError(io.grpc.Status.INTERNAL.withDescription(failure.getMessage()).withCause(failure).asRuntimeException());\n")
				.append("    }\n  }\n}\n");
		return new DmnGrpcGeneratorResult(fqcn, Map.of(fqcn, sb.toString()));
	}

	private record Invocable(RuntimeBkm bkm, List<String> outputs) {
	}

	private static Map<String, Invocable> invocables(DmnCompilationResult compilation) {
		Map<Integer, RuntimeBkm> bySlot = new HashMap<>();
		compilation.optimizedRuntimeModel().orElseThrow().model().businessKnowledgeModels()
				.forEach(bkm -> bySlot.put(bkm.resultSlot(), bkm));
		String rootNs = compilation.semanticResult().model(compilation.rootId()).map(m -> m.identity().namespace())
				.orElse("");
		var result = new LinkedHashMap<String, Invocable>();
		int slot = 0;
		for (var semantic : compilation.semanticResult().models()) {
			boolean isRoot = semantic.identity().namespace().equals(rootNs);
			for (var element : semantic.model().getDrgElementsList()) {
				if (element.hasInputData() || element.hasDecision()) {
					slot++;
				} else if (element.hasBusinessKnowledgeModel() || element.hasDecisionService()) {
					RuntimeBkm bkm = bySlot.get(slot++);
					if (bkm == null || bkm.functionKind() != RuntimeFunctionKind.FEEL)
						continue;
					String name = element.hasDecisionService()
							? element.getDecisionService().getNode().getName()
							: element.getBusinessKnowledgeModel().getNode().getName();
					var outputs = new ArrayList<String>();
					if (element.hasDecisionService()) {
						for (var reference : element.getDecisionService().getOutputDecisionsList()) {
							String href = reference.getHref();
							int hash = href.lastIndexOf('#');
							String targetNs = hash > 0 ? href.substring(0, hash) : semantic.identity().namespace();
							String id = hash >= 0 ? href.substring(hash + 1) : href;
							var targetSemantic = compilation.semanticResult().models().stream()
									.filter(m -> m.identity().namespace().equals(targetNs)).findFirst()
									.orElse(semantic);
							String localOutput = targetSemantic.model().getDrgElementsList().stream()
									.filter(node -> node.hasDecision()
											&& node.getDecision().getNode().getId().equals(id))
									.map(node -> node.getDecision().getNode().getName()).findFirst()
									.orElseThrow(() -> new IllegalArgumentException("Unknown service output " + href));
							String output = localOutput;
							if (!semantic.identity().namespace().equals(targetNs)) {
								for (var imp : semantic.model().getImportsList()) {
									if (targetNs.equals(imp.getNamespace()) && imp.getName() != null
											&& !imp.getName().isBlank()) {
										output = imp.getName() + "." + localOutput;
										break;
									}
								}
							}
							outputs.add(output);
						}
					} else {
						outputs.add(name);
					}
					if (isRoot) {
						result.put(name, new Invocable(bkm, List.copyOf(outputs)));
					} else {
						result.putIfAbsent(name, new Invocable(bkm, List.copyOf(outputs)));
					}
				}
			}
		}
		return result;
	}

	private static void emitInvocation(StringBuilder sb, String name, Invocable invocation) {
		var parameters = invocation.bkm().function().orElseThrow().parameters();
		sb.append("        if (request.getInvocableName().equals(").append(quote(name)).append(")) {\n")
				.append("          Object result = null;\n")
				.append("          if (request.getArgumentsMap().keySet().equals(java.util.Set.of(");
		for (int i = 0; i < parameters.size(); i++) {
			if (i > 0)
				sb.append(", ");
			sb.append(quote(parameters.get(i).name()));
		}
		sb.append("))) {\n            Object[] args = new Object[").append(parameters.size()).append("];\n");
		for (int i = 0; i < parameters.size(); i++) {
			sb.append("            args[").append(i)
					.append("] = DmnGrpcValueConverter.toJavaObject(request.getArgumentsOrThrow(")
					.append(quote(parameters.get(i).name())).append("));\n");
		}
		sb.append("            slots = engine.evaluate(slots);\n").append("            result = engine.evaluateBkm(")
				.append(invocation.bkm().resultSlot()).append(", args, slots);\n          }\n")
				.append("          response.setInvocationResult(DmnGrpcValueConverter.toProtoValue(result));\n");
		for (String output : invocation.outputs()) {
			if (invocation.outputs().size() > 1) {
				sb.append(
						"          if (result != null && (!(result instanceof Map<?,?>) || !((Map<?,?>)result).containsKey(")
						.append(quote(output))
						.append("))) throw new IllegalStateException(\"Invocation omitted declared output\");\n");
			}
			sb.append("          response.putOutputs(").append(quote(output))
					.append(", DmnGrpcValueConverter.toProtoValue(");
			sb.append(invocation.outputs().size() > 1
					? "result == null ? null : ((Map<?,?>)result).get(" + quote(output) + ")"
					: "result");
			sb.append("));\n");
		}
		sb.append("          observer.onNext(response.build()); observer.onCompleted(); return;\n        }\n");
	}

	private static void emitChunkedSlotMap(StringBuilder sb, String builderName, String chunkPrefix,
			Map<String, Integer> entries) {
		int chunkSize = 200;
		List<Map.Entry<String, Integer>> list = new ArrayList<>(entries.entrySet());
		int chunks = (list.size() + chunkSize - 1) / chunkSize;
		sb.append("  private static Map<String, Integer> ").append(builderName).append("() {\n");
		sb.append("    java.util.LinkedHashMap<String, Integer> map = new java.util.LinkedHashMap<>();\n");
		for (int c = 0; c < chunks; c++) {
			sb.append("    ").append(chunkPrefix).append(c).append("(map);\n");
		}
		sb.append("    return java.util.Collections.unmodifiableMap(map);\n  }\n");
		for (int c = 0; c < chunks; c++) {
			sb.append("  private static void ").append(chunkPrefix).append(c)
					.append("(java.util.Map<String, Integer> map) {\n");
			int end = Math.min((c + 1) * chunkSize, list.size());
			for (int i = c * chunkSize; i < end; i++) {
				var e = list.get(i);
				sb.append("    map.put(").append(quote(e.getKey())).append(", ").append(e.getValue()).append(");\n");
			}
			sb.append("  }\n");
		}
	}

	private static String quote(String value) {
		return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "\\r").replace("\n", "\\n")
				.replace("\t", "\\t") + "\"";
	}
}
