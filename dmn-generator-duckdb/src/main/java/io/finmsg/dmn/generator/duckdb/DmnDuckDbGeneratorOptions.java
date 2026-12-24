package io.finmsg.dmn.generator.duckdb;

import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import java.util.*;

/**
 * Configuration options for {@link DmnDuckDbGenerator} ({@code IDEA-023}).
 */
public final class DmnDuckDbGeneratorOptions {

	public static final String DEFAULT_INPUT_RELATION = "input_events";
	public static final String DEFAULT_VIEW_NAME = "dmn_decisions_view";
	public static final int DEFAULT_DECIMAL_PRECISION = 38;
	public static final int DEFAULT_DECIMAL_SCALE = 10;

	private final String inputRelation;
	private final String viewName;
	private final int decimalPrecision;
	private final int decimalScale;
	private final Map<Integer, String> customSlotNames;
	private final Set<Integer> targetDecisionIds;
	private final ExternalJavaPolicy externalJavaPolicy;

	public DmnDuckDbGeneratorOptions(String inputRelation, String viewName, int decimalPrecision, int decimalScale,
			Map<Integer, String> customSlotNames) {
		this(inputRelation, viewName, decimalPrecision, decimalScale, customSlotNames, Set.of(),
				ExternalJavaPolicy.denyAll());
	}

	private DmnDuckDbGeneratorOptions(String inputRelation, String viewName, int decimalPrecision, int decimalScale,
			Map<Integer, String> customSlotNames, Set<Integer> targetDecisionIds,
			ExternalJavaPolicy externalJavaPolicy) {
		this.inputRelation = (inputRelation == null || inputRelation.isBlank())
				? DEFAULT_INPUT_RELATION
				: inputRelation.trim();
		this.viewName = (viewName == null || viewName.isBlank()) ? DEFAULT_VIEW_NAME : viewName.trim();
		if (decimalPrecision < 1 || decimalPrecision > 38) {
			throw new IllegalArgumentException("decimalPrecision must be in [1, 38]: " + decimalPrecision);
		}
		if (decimalScale < 0 || decimalScale > decimalPrecision) {
			throw new IllegalArgumentException("decimalScale must be in [0, precision]: " + decimalScale);
		}
		this.decimalPrecision = decimalPrecision;
		this.decimalScale = decimalScale;
		this.customSlotNames = customSlotNames == null
				? Map.of()
				: Collections.unmodifiableMap(new LinkedHashMap<>(customSlotNames));
		this.targetDecisionIds = targetDecisionIds == null
				? Set.of()
				: Collections.unmodifiableSet(new LinkedHashSet<>(targetDecisionIds));
		this.externalJavaPolicy = externalJavaPolicy == null ? ExternalJavaPolicy.denyAll() : externalJavaPolicy;
	}

	public static DmnDuckDbGeneratorOptions defaults() {
		return new DmnDuckDbGeneratorOptions(DEFAULT_INPUT_RELATION, DEFAULT_VIEW_NAME, DEFAULT_DECIMAL_PRECISION,
				DEFAULT_DECIMAL_SCALE, Map.of());
	}

	public static DmnDuckDbGeneratorOptions of(String inputRelation, Map<Integer, String> customSlotNames) {
		return new DmnDuckDbGeneratorOptions(inputRelation, DEFAULT_VIEW_NAME, DEFAULT_DECIMAL_PRECISION,
				DEFAULT_DECIMAL_SCALE, Objects.requireNonNullElse(customSlotNames, Map.of()));
	}

	public DmnDuckDbGeneratorOptions withTargetDecisionIds(Set<Integer> targetDecisionIds) {
		return new DmnDuckDbGeneratorOptions(inputRelation, viewName, decimalPrecision, decimalScale, customSlotNames,
				targetDecisionIds, externalJavaPolicy);
	}

	public DmnDuckDbGeneratorOptions withExternalJavaPolicy(ExternalJavaPolicy policy) {
		return new DmnDuckDbGeneratorOptions(inputRelation, viewName, decimalPrecision, decimalScale, customSlotNames,
				targetDecisionIds, policy);
	}

	public String inputRelation() {
		return inputRelation;
	}

	public String viewName() {
		return viewName;
	}

	public int decimalPrecision() {
		return decimalPrecision;
	}

	public int decimalScale() {
		return decimalScale;
	}

	public String decimalSqlType() {
		return "DECIMAL(" + decimalPrecision + ", " + decimalScale + ")";
	}

	public Map<Integer, String> customSlotNames() {
		return customSlotNames;
	}

	public Set<Integer> targetDecisionIds() {
		return targetDecisionIds;
	}

	public ExternalJavaPolicy externalJavaPolicy() {
		return externalJavaPolicy;
	}
}
