package io.finmsg.dmn.generator.kql;

import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Configuration options for pure Microsoft KQL code generation (ADR-0029).
 */
public record DmnKqlGeneratorOptions(String inputTableName, KqlOutputMode outputMode, Optional<String> functionName,
		String folder, Optional<String> docstring, List<String> passthroughColumns,
		Map<Integer, String> customSlotNames, Set<Integer> targetDecisionIds, Optional<String> modelName,
		Optional<String> modelNamespace, Optional<String> dmnirSha256, ExternalJavaPolicy externalJavaPolicy) {

	public static final String DEFAULT_INPUT_TABLE = "InputEvents";
	public static final String DEFAULT_FOLDER = "dmn";

	public DmnKqlGeneratorOptions {
		Objects.requireNonNull(inputTableName, "inputTableName");
		if (inputTableName.isBlank()) {
			throw new IllegalArgumentException("inputTableName must not be blank.");
		}
		Objects.requireNonNull(outputMode, "outputMode");
		functionName = Objects.requireNonNull(functionName, "functionName");
		if (functionName.isPresent() && functionName.get().isBlank()) {
			throw new IllegalArgumentException("functionName must not be blank when present.");
		}
		Objects.requireNonNull(folder, "folder");
		docstring = Objects.requireNonNull(docstring, "docstring");
		passthroughColumns = List.copyOf(Objects.requireNonNull(passthroughColumns, "passthroughColumns"));
		customSlotNames = Map.copyOf(Objects.requireNonNull(customSlotNames, "customSlotNames"));
		targetDecisionIds = Set.copyOf(Objects.requireNonNull(targetDecisionIds, "targetDecisionIds"));
		modelName = Objects.requireNonNull(modelName, "modelName");
		modelNamespace = Objects.requireNonNull(modelNamespace, "modelNamespace");
		dmnirSha256 = Objects.requireNonNull(dmnirSha256, "dmnirSha256");
		Objects.requireNonNull(externalJavaPolicy, "externalJavaPolicy");
	}

	public static DmnKqlGeneratorOptions defaults() {
		return new DmnKqlGeneratorOptions(DEFAULT_INPUT_TABLE, KqlOutputMode.TABULAR_QUERY, Optional.empty(),
				DEFAULT_FOLDER, Optional.empty(), List.of(), Map.of(), Set.of(), Optional.empty(), Optional.empty(),
				Optional.empty(), ExternalJavaPolicy.denyAll());
	}

	public static DmnKqlGeneratorOptions tabularQuery(String inputTableName, Map<Integer, String> customSlotNames) {
		return new DmnKqlGeneratorOptions(inputTableName, KqlOutputMode.TABULAR_QUERY, Optional.empty(), DEFAULT_FOLDER,
				Optional.empty(), List.of(), customSlotNames, Set.of(), Optional.empty(), Optional.empty(),
				Optional.empty(), ExternalJavaPolicy.denyAll());
	}

	public static DmnKqlGeneratorOptions storedFunction(String functionName, Map<Integer, String> customSlotNames) {
		return new DmnKqlGeneratorOptions("T", KqlOutputMode.STORED_FUNCTION, Optional.of(functionName), DEFAULT_FOLDER,
				Optional.empty(), List.of(), customSlotNames, Set.of(), Optional.empty(), Optional.empty(),
				Optional.empty(), ExternalJavaPolicy.denyAll());
	}

	public DmnKqlGeneratorOptions withPassthroughColumns(List<String> columns) {
		return new DmnKqlGeneratorOptions(inputTableName, outputMode, functionName, folder, docstring, columns,
				customSlotNames, targetDecisionIds, modelName, modelNamespace, dmnirSha256, externalJavaPolicy);
	}

	public DmnKqlGeneratorOptions withTargetDecisionIds(Set<Integer> decisionIds) {
		return new DmnKqlGeneratorOptions(inputTableName, outputMode, functionName, folder, docstring,
				passthroughColumns, customSlotNames, decisionIds, modelName, modelNamespace, dmnirSha256,
				externalJavaPolicy);
	}

	public DmnKqlGeneratorOptions withMetadata(String name, String namespace, String sha256) {
		return new DmnKqlGeneratorOptions(inputTableName, outputMode, functionName, folder, docstring,
				passthroughColumns, customSlotNames, targetDecisionIds,
				name == null || name.isBlank() ? Optional.empty() : Optional.of(name),
				namespace == null || namespace.isBlank() ? Optional.empty() : Optional.of(namespace),
				sha256 == null || sha256.isBlank() ? Optional.empty() : Optional.of(sha256), externalJavaPolicy);
	}

	public DmnKqlGeneratorOptions withFolderAndDocstring(String newFolder, String newDocstring) {
		return new DmnKqlGeneratorOptions(inputTableName, outputMode, functionName,
				newFolder == null ? DEFAULT_FOLDER : newFolder,
				newDocstring == null || newDocstring.isBlank() ? Optional.empty() : Optional.of(newDocstring),
				passthroughColumns, customSlotNames, targetDecisionIds, modelName, modelNamespace, dmnirSha256,
				externalJavaPolicy);
	}

	public DmnKqlGeneratorOptions withExternalJavaPolicy(ExternalJavaPolicy policy) {
		return new DmnKqlGeneratorOptions(inputTableName, outputMode, functionName, folder, docstring,
				passthroughColumns, customSlotNames, targetDecisionIds, modelName, modelNamespace, dmnirSha256, policy);
	}
}
