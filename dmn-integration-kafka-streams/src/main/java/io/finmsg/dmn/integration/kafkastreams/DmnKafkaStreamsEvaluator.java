package io.finmsg.dmn.integration.kafkastreams;

import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import io.finmsg.dmn.dmnir.codec.DmnIrCanonicalizer;
import io.finmsg.dmn.ir.RuntimeModel;
import io.finmsg.dmn.runtime.DmnDecisionTrace;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import io.finmsg.dmn.runtime.DmnTracedEvaluationResult;
import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Immutable, thread-safe DMN evaluator for Apache Kafka Streams 4.x topologies
 * (ADR-0022).
 *
 * <p>
 * Supports both in-process {@link DmnRuntime} execution (with optional
 * zero-overhead-when-disabled {@link DmnRuntime#evaluateWithTrace}) and
 * zero-reflection Generated Java decision functions, always emitting a
 * {@code dmn.outcome/1} {@link DmnOutcomeEnvelope}.
 */
public final class DmnKafkaStreamsEvaluator {

	private final String modelDigest;
	private final String modelVersion;
	private final String decisionName;
	private final Function<Map<String, Object>, DmnOutcomeEnvelope> delegate;

	private DmnKafkaStreamsEvaluator(String modelDigest, String modelVersion, String decisionName,
			Function<Map<String, Object>, DmnOutcomeEnvelope> delegate) {
		this.modelDigest = modelDigest;
		this.modelVersion = modelVersion;
		this.decisionName = Objects.requireNonNull(decisionName, "decisionName");
		this.delegate = Objects.requireNonNull(delegate, "delegate");
	}

	/**
	 * Verifies raw {@code DMNIR v1.0} bytes via {@link DmnIrArtifactReader} and
	 * computes their ADR-0027 canonical-wire-bytes SHA-256 digest
	 * ({@code sha256:<64-hex>}).
	 */
	public static String canonicalDigestOfDmnIr(byte[] dmnirBytes) {
		Objects.requireNonNull(dmnirBytes, "dmnirBytes");
		DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrArtifactReader().read(dmnirBytes);
		return DmnIrCanonicalizer.sha256(verified.artifact());
	}

	/**
	 * Creates an immutable evaluator backed by {@link DmnRuntime} with default-deny
	 * {@link ExternalJavaPolicy#denyAll()}.
	 *
	 * @param model
	 *            compiled {@link RuntimeModel}
	 * @param inputSlotsByName
	 *            map of input data name -&gt; runtime value slot index
	 * @param decisionSlotsByName
	 *            map of decision name -&gt; runtime result slot index
	 * @param targetDecisionName
	 *            single decision to return, or {@code null} / {@code "*"} to return
	 *            all decisions as a map
	 * @param modelDigest
	 *            canonical SHA-256 digest (e.g. from
	 *            {@link #canonicalDigestOfDmnIr(byte[])})
	 * @param modelVersion
	 *            optional caller-supplied model version string
	 * @param traceEnabled
	 *            whether to capture {@code DmnExecutionTrace} in the outcome
	 *            envelope
	 */
	public static DmnKafkaStreamsEvaluator forRuntimeModel(RuntimeModel model, Map<String, Integer> inputSlotsByName,
			Map<String, Integer> decisionSlotsByName, String targetDecisionName, String modelDigest,
			String modelVersion, boolean traceEnabled) {
		return forRuntimeModel(model, inputSlotsByName, decisionSlotsByName, targetDecisionName, modelDigest,
				modelVersion, traceEnabled, ExternalJavaPolicy.denyAll());
	}

	/**
	 * Creates an immutable evaluator backed by {@link DmnRuntime} with an explicit
	 * {@link ExternalJavaPolicy}.
	 */
	public static DmnKafkaStreamsEvaluator forRuntimeModel(RuntimeModel model, Map<String, Integer> inputSlotsByName,
			Map<String, Integer> decisionSlotsByName, String targetDecisionName, String modelDigest,
			String modelVersion, boolean traceEnabled, ExternalJavaPolicy externalJavaPolicy) {
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(inputSlotsByName, "inputSlotsByName");
		Objects.requireNonNull(decisionSlotsByName, "decisionSlotsByName");
		Objects.requireNonNull(externalJavaPolicy, "externalJavaPolicy");

		Map<String, Integer> immutableInputs = Map.copyOf(inputSlotsByName);
		Map<String, Integer> immutableDecisions = Collections.unmodifiableMap(new LinkedHashMap<>(decisionSlotsByName));
		Map<Integer, String> decisionNameBySlot = new HashMap<>();
		for (var entry : immutableDecisions.entrySet()) {
			decisionNameBySlot.put(entry.getValue(), entry.getKey());
		}

		boolean singleDecision = targetDecisionName != null && !targetDecisionName.isBlank()
				&& !"*".equals(targetDecisionName);
		if (singleDecision && !immutableDecisions.containsKey(targetDecisionName)) {
			throw new IllegalArgumentException(
					"Unknown target decision '" + targetDecisionName + "'; available: " + immutableDecisions.keySet());
		}
		String effectiveDecisionName = singleDecision ? targetDecisionName : "*";
		DmnRuntime runtime = new DmnRuntime(externalJavaPolicy);

		return new DmnKafkaStreamsEvaluator(modelDigest, modelVersion, effectiveDecisionName, inputs -> {
			try {
				Map<Integer, Object> slotInputs = new HashMap<>(immutableInputs.size() * 2);
				for (var entry : immutableInputs.entrySet()) {
					String name = entry.getKey();
					if (inputs.containsKey(name)) {
						slotInputs.put(entry.getValue(), inputs.get(name));
					} else {
						// Explicit missing input binds to null rather than crashing with missing slot
						slotInputs.put(entry.getValue(), null);
					}
				}
				// Allow optional decision overrides supplied in inputs map
				for (var entry : immutableDecisions.entrySet()) {
					if (inputs.containsKey(entry.getKey())) {
						slotInputs.put(entry.getValue(), inputs.get(entry.getKey()));
					}
				}

				DmnEvaluationResult evalResult;
				List<Map<String, Object>> traceList = null;
				if (traceEnabled) {
					DmnTracedEvaluationResult traced = runtime.evaluateWithTrace(model, slotInputs);
					evalResult = traced.result();
					traceList = formatTrace(traced.trace().decisions(), decisionNameBySlot);
				} else {
					evalResult = runtime.evaluate(model, slotInputs);
				}

				Object output;
				if (singleDecision) {
					output = evalResult.value(immutableDecisions.get(effectiveDecisionName));
				} else {
					Map<String, Object> all = new LinkedHashMap<>();
					for (var entry : immutableDecisions.entrySet()) {
						all.put(entry.getKey(), evalResult.value(entry.getValue()));
					}
					output = all;
				}
				return DmnOutcomeEnvelope.ok(modelDigest, modelVersion, effectiveDecisionName, output, traceList);
			} catch (RuntimeException ex) {
				String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
				return DmnOutcomeEnvelope.evaluationError(modelDigest, modelVersion, effectiveDecisionName, msg, null,
						null);
			}
		});
	}

	/**
	 * Creates an immutable evaluator wrapping a zero-reflection Generated Java
	 * decision function ({@code dmn-generator-java}).
	 */
	public static DmnKafkaStreamsEvaluator forFunction(String decisionName, String modelDigest, String modelVersion,
			Function<Map<String, Object>, Object> evaluatorFn) {
		Objects.requireNonNull(decisionName, "decisionName");
		Objects.requireNonNull(evaluatorFn, "evaluatorFn");
		return new DmnKafkaStreamsEvaluator(modelDigest, modelVersion, decisionName, inputs -> {
			try {
				Object output = evaluatorFn.apply(inputs);
				return DmnOutcomeEnvelope.ok(modelDigest, modelVersion, decisionName, output, null);
			} catch (RuntimeException ex) {
				String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
				return DmnOutcomeEnvelope.evaluationError(modelDigest, modelVersion, decisionName, msg, null, null);
			}
		});
	}

	/**
	 * Evaluates the supplied exact FEEL input bindings and returns a
	 * {@code dmn.outcome/1} {@link DmnOutcomeEnvelope} without throwing runtime
	 * evaluation exceptions.
	 */
	public DmnOutcomeEnvelope evaluate(Map<String, Object> inputs) {
		Objects.requireNonNull(inputs, "inputs");
		return delegate.apply(inputs);
	}

	public String modelDigest() {
		return modelDigest;
	}

	public String modelVersion() {
		return modelVersion;
	}

	public String decisionName() {
		return decisionName;
	}

	private static List<Map<String, Object>> formatTrace(List<DmnDecisionTrace> decisions,
			Map<Integer, String> decisionNameBySlot) {
		List<Map<String, Object>> out = new ArrayList<>(decisions.size());
		for (DmnDecisionTrace dt : decisions) {
			Map<String, Object> entry = new LinkedHashMap<>();
			entry.put("decisionId", dt.decisionId());
			entry.put("decisionName", decisionNameBySlot.getOrDefault(dt.resultSlot(), "#" + dt.decisionId()));
			entry.put("overridden", dt.overridden());
			entry.put("result", dt.result());
			entry.put("hitPolicy", dt.hitPolicy().map(Enum::name).orElse(null));
			entry.put("matchedRuleIndices", dt.matchedRuleIndices());
			entry.put("selectedRuleIndices", dt.selectedRuleIndices());
			entry.put("usedDefaultOutput", dt.usedDefaultOutput());
			out.add(entry);
		}
		return out;
	}
}
