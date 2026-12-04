package io.finmsg.dmn.dmnir.codec;

import io.finmsg.dmn.dmnir.proto.v0.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Deterministic canonicalizer and canonical-wire-bytes SHA-256 digester for
 * portable DMNIR artifacts (ADR-0027).
 */
public final class DmnIrCanonicalizer {
	private static final char[] HEX = "0123456789abcdef".toCharArray();

	private static final Comparator<String> UTF8_ORDER = (a, b) -> Arrays
			.compareUnsigned(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));

	private static final Comparator<DmnIrReference> REF_ORDER = Comparator
			.comparing(DmnIrReference::getModelNamespace, UTF8_ORDER)
			.thenComparing(DmnIrReference::getElementId, UTF8_ORDER);

	private DmnIrCanonicalizer() {
	}

	/**
	 * Returns a deterministically ordered copy of {@code artifact} conforming to
	 * ADR-0027 canonical graph ordering rules.
	 */
	public static DmnIrArtifact canonicalize(DmnIrArtifact artifact) {
		Objects.requireNonNull(artifact, "artifact");
		DmnIrArtifact.Builder out = artifact.toBuilder();

		// Required capabilities: for v1+, "dmnir.v1" first followed by sorted extras;
		// for legacy v0, preserve exact ordered profile capabilities.
		if (artifact.hasSchemaVersion() && artifact.getSchemaVersion().getMajor() >= 1) {
			List<String> caps = new ArrayList<>(artifact.getRequiredCapabilitiesList());
			caps.sort((a, b) -> {
				boolean aBase = DmnIrArtifactReader.V1_CAPABILITY.equals(a);
				boolean bBase = DmnIrArtifactReader.V1_CAPABILITY.equals(b);
				if (aBase != bBase) {
					return aBase ? -1 : 1;
				}
				return UTF8_ORDER.compare(a, b);
			});
			out.clearRequiredCapabilities().addAllRequiredCapabilities(caps);
		}

		// Canonicalize and sort models by namespace (UTF-8 code-point order).
		List<DmnIrModel> sortedModels = artifact.getModelsList().stream().map(DmnIrCanonicalizer::canonicalizeModel)
				.sorted(Comparator.comparing(DmnIrModel::getNamespace, UTF8_ORDER)).toList();
		out.clearModels().addAllModels(sortedModels);

		// Deterministic topological evaluation_order with (model_namespace, element_id)
		// UTF-8 tie-breaking (Kahn's algorithm with min-heap).
		List<DmnIrReference> canonicalEvalOrder = canonicalizeEvaluationOrder(sortedModels,
				artifact.getEvaluationOrderList());
		out.clearEvaluationOrder().addAllEvaluationOrder(canonicalEvalOrder);

		return out.build();
	}

	/**
	 * Returns the canonical Protobuf wire bytes of {@code artifact}.
	 */
	public static byte[] canonicalBytes(DmnIrArtifact artifact) {
		return canonicalize(artifact).toByteArray();
	}

	/**
	 * Computes the ADR-0027 canonical-wire-bytes SHA-256 digest
	 * ({@code sha256:...}) of {@code artifact}.
	 */
	public static String sha256(DmnIrArtifact artifact) {
		return sha256(canonicalBytes(artifact));
	}

	/**
	 * Computes the lowercase {@code sha256:<64-hex>} digest over {@code bytes}.
	 */
	public static String sha256(byte[] bytes) {
		Objects.requireNonNull(bytes, "bytes");
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
			char[] chars = new char[7 + digest.length * 2];
			"sha256:".getChars(0, 7, chars, 0);
			for (int i = 0; i < digest.length; i++) {
				int b = digest[i] & 0xff;
				chars[7 + i * 2] = HEX[b >>> 4];
				chars[7 + i * 2 + 1] = HEX[b & 0x0f];
			}
			return new String(chars);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 not available", e);
		}
	}

	private static DmnIrModel canonicalizeModel(DmnIrModel model) {
		DmnIrModel.Builder out = model.toBuilder();

		List<DmnIrImport> imports = model.getImportsList().stream().sorted(Comparator
				.comparing(DmnIrImport::getName, UTF8_ORDER).thenComparing(DmnIrImport::getModelNamespace, UTF8_ORDER))
				.toList();
		out.clearImports().addAllImports(imports);

		List<DmnIrInput> inputs = model.getInputsList().stream()
				.sorted(Comparator.comparing(i -> i.getIdentity().getId(), UTF8_ORDER)).toList();
		out.clearInputs().addAllInputs(inputs);

		List<DmnIrDecision> decisions = model.getDecisionsList().stream().map(DmnIrCanonicalizer::canonicalizeDecision)
				.sorted(Comparator.comparing(d -> d.getIdentity().getId(), UTF8_ORDER)).toList();
		out.clearDecisions().addAllDecisions(decisions);

		List<DmnIrRecordDefinition> records = model.getRecordDefinitionsList().stream()
				.sorted(Comparator.comparing(r -> r.getIdentity().getId(), UTF8_ORDER)).toList();
		out.clearRecordDefinitions().addAllRecordDefinitions(records);

		List<DmnIrCollectionDefinition> collections = model.getCollectionDefinitionsList().stream()
				.sorted(Comparator.comparing(c -> c.getIdentity().getId(), UTF8_ORDER)).toList();
		out.clearCollectionDefinitions().addAllCollectionDefinitions(collections);

		List<DmnIrBkm> bkms = model.getBkmsList().stream().map(DmnIrCanonicalizer::canonicalizeBkm)
				.sorted(Comparator.comparing(b -> b.getIdentity().getId(), UTF8_ORDER)).toList();
		out.clearBkms().addAllBkms(bkms);

		List<DmnIrDecisionService> services = model.getDecisionServicesList().stream()
				.map(DmnIrCanonicalizer::canonicalizeDecisionService)
				.sorted(Comparator.comparing(s -> s.getIdentity().getId(), UTF8_ORDER)).toList();
		out.clearDecisionServices().addAllDecisionServices(services);

		return out.build();
	}

	private static DmnIrDecision canonicalizeDecision(DmnIrDecision decision) {
		DmnIrDecision.Builder out = decision.toBuilder();
		if (decision.getDependenciesCount() > 1) {
			List<DmnIrReference> deps = decision.getDependenciesList().stream().sorted(REF_ORDER).toList();
			out.clearDependencies().addAllDependencies(deps);
		}
		if (decision.getKnowledgeDependenciesCount() > 1) {
			List<DmnIrReference> kdeps = decision.getKnowledgeDependenciesList().stream().sorted(REF_ORDER).toList();
			out.clearKnowledgeDependencies().addAllKnowledgeDependencies(kdeps);
		}
		return out.build();
	}

	private static DmnIrBkm canonicalizeBkm(DmnIrBkm bkm) {
		if (bkm.getKnowledgeDependenciesCount() <= 1) {
			return bkm;
		}
		List<DmnIrReference> kdeps = bkm.getKnowledgeDependenciesList().stream().sorted(REF_ORDER).toList();
		return bkm.toBuilder().clearKnowledgeDependencies().addAllKnowledgeDependencies(kdeps).build();
	}

	private static DmnIrDecisionService canonicalizeDecisionService(DmnIrDecisionService service) {
		DmnIrDecisionService.Builder out = service.toBuilder();
		if (service.getOutputDecisionsCount() > 1) {
			out.clearOutputDecisions()
					.addAllOutputDecisions(service.getOutputDecisionsList().stream().sorted(REF_ORDER).toList());
		}
		if (service.getEncapsulatedDecisionsCount() > 1) {
			out.clearEncapsulatedDecisions().addAllEncapsulatedDecisions(
					service.getEncapsulatedDecisionsList().stream().sorted(REF_ORDER).toList());
		}
		if (service.getInputDecisionsCount() > 1) {
			out.clearInputDecisions()
					.addAllInputDecisions(service.getInputDecisionsList().stream().sorted(REF_ORDER).toList());
		}
		if (service.getInputDataCount() > 1) {
			out.clearInputData().addAllInputData(service.getInputDataList().stream().sorted(REF_ORDER).toList());
		}
		return out.build();
	}

	private static List<DmnIrReference> canonicalizeEvaluationOrder(List<DmnIrModel> models,
			List<DmnIrReference> existingOrder) {
		Map<DmnIrReference, DmnIrDecision> decisionMap = new HashMap<>();
		for (DmnIrModel model : models) {
			for (DmnIrDecision decision : model.getDecisionsList()) {
				DmnIrReference ref = DmnIrReference.newBuilder().setModelNamespace(model.getNamespace())
						.setElementId(decision.getIdentity().getId()).build();
				decisionMap.put(ref, decision);
			}
		}
		if (decisionMap.isEmpty() || existingOrder.size() != decisionMap.size()) {
			return existingOrder;
		}
		Map<DmnIrReference, Integer> inDegree = new HashMap<>();
		Map<DmnIrReference, List<DmnIrReference>> dependents = new HashMap<>();
		for (DmnIrReference ref : decisionMap.keySet()) {
			inDegree.put(ref, 0);
			dependents.put(ref, new ArrayList<>());
		}
		for (var entry : decisionMap.entrySet()) {
			DmnIrReference target = entry.getKey();
			for (DmnIrReference dep : entry.getValue().getDependenciesList()) {
				if (decisionMap.containsKey(dep)) {
					inDegree.merge(target, 1, Integer::sum);
					dependents.get(dep).add(target);
				}
			}
		}
		PriorityQueue<DmnIrReference> ready = new PriorityQueue<>(REF_ORDER);
		for (var entry : inDegree.entrySet()) {
			if (entry.getValue() == 0) {
				ready.add(entry.getKey());
			}
		}
		List<DmnIrReference> result = new ArrayList<>(decisionMap.size());
		while (!ready.isEmpty()) {
			DmnIrReference next = ready.poll();
			result.add(next);
			for (DmnIrReference dependent : dependents.get(next)) {
				int remaining = inDegree.merge(dependent, -1, Integer::sum);
				if (remaining == 0) {
					ready.add(dependent);
				}
			}
		}
		return result.size() == decisionMap.size() ? result : existingOrder;
	}
}
