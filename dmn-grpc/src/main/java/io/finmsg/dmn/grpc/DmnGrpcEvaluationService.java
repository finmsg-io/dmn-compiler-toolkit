package io.finmsg.dmn.grpc;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import io.grpc.stub.StreamObserver;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Thread-safe, zero-reflection
 * {@link DmnEvaluationServiceGrpc.DmnEvaluationServiceImplBase} serving one or
 * more pre-compiled {@link DmnCompiledModel} instances over gRPC with an
 * explicit {@link ExternalJavaPolicy} (default-deny).
 */
public final class DmnGrpcEvaluationService extends DmnEvaluationServiceGrpc.DmnEvaluationServiceImplBase {

	private final DmnCompiledModel defaultModel;
	private final Map<String, DmnCompiledModel> byName;
	private final Map<String, DmnCompiledModel> byNamespace;
	private final DmnRuntime runtime;

	public DmnGrpcEvaluationService(List<DmnCompiledModel> models) {
		this(models, ExternalJavaPolicy.denyAll());
	}

	public DmnGrpcEvaluationService(List<DmnCompiledModel> models, ExternalJavaPolicy externalJavaPolicy) {
		Objects.requireNonNull(models, "models");
		Objects.requireNonNull(externalJavaPolicy, "externalJavaPolicy");
		if (models.isEmpty()) {
			throw new IllegalArgumentException("At least one compiled DMN model is required.");
		}
		this.defaultModel = models.get(0);
		Map<String, DmnCompiledModel> names = new LinkedHashMap<>();
		Map<String, DmnCompiledModel> namespaces = new LinkedHashMap<>();
		for (DmnCompiledModel model : models) {
			if (model.modelName() != null && !model.modelName().isBlank()) {
				names.putIfAbsent(model.modelName(), model);
			}
			if (model.namespace() != null && !model.namespace().isBlank()) {
				namespaces.putIfAbsent(model.namespace(), model);
			}
		}
		this.byName = Map.copyOf(names);
		this.byNamespace = Map.copyOf(namespaces);
		this.runtime = new DmnRuntime(externalJavaPolicy);
	}

	public int modelCount() {
		return Math.max(1, Math.max(byName.size(), byNamespace.size()));
	}

	@Override
	public void evaluate(DmnEvaluationRequest request, StreamObserver<DmnEvaluationResponse> responseObserver) {
		DmnEvaluationResponse.Builder response = DmnEvaluationResponse.newBuilder();
		try {
			DmnCompiledModel model = resolveModel(request);
			if (model == null) {
				response.addErrors(EvaluationError
						.newBuilder().setCode("MODEL_NOT_FOUND").setMessage("No loaded model matches name='"
								+ request.getModelName() + "', namespace='" + request.getModelNamespace() + "'")
						.build());
				responseObserver.onNext(response.build());
				responseObserver.onCompleted();
				return;
			}
			response.setModelName(model.modelName());
			response.setModelNamespace(model.namespace());

			Map<Integer, Object> slotInputs = new HashMap<>();
			for (Integer slot : model.inputSlots().values()) {
				slotInputs.put(slot, null);
			}
			for (Map.Entry<String, Value> entry : request.getInputsMap().entrySet()) {
				Integer slot = model.inputSlots().get(entry.getKey());
				if (slot != null) {
					slotInputs.put(slot, DmnGrpcValueConverter.toJavaObject(entry.getValue()));
				}
			}

			DmnEvaluationResult result = runtime.evaluate(model.optimizedModel().model(), slotInputs);
			for (Map.Entry<String, Integer> dec : model.decisionSlots().entrySet()) {
				Object value = result.value(dec.getValue());
				response.putOutputs(dec.getKey(), DmnGrpcValueConverter.toProtoValue(value));
			}
		} catch (Exception ex) {
			response.addErrors(EvaluationError.newBuilder().setCode("EVALUATION_ERROR")
					.setMessage(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()).build());
		}
		responseObserver.onNext(response.build());
		responseObserver.onCompleted();
	}

	private DmnCompiledModel resolveModel(DmnEvaluationRequest request) {
		String ns = request.getModelNamespace();
		String name = request.getModelName();
		if (ns.isEmpty() && name.isEmpty()) {
			return defaultModel;
		}
		if (!ns.isEmpty() && byNamespace.containsKey(ns)) {
			return byNamespace.get(ns);
		}
		if (!name.isEmpty() && byName.containsKey(name)) {
			return byName.get(name);
		}
		return null;
	}
}
