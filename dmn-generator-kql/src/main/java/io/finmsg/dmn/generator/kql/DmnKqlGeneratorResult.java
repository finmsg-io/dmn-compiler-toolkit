package io.finmsg.dmn.generator.kql;

import java.util.Map;
import java.util.Objects;

/**
 * Output of {@link DmnKqlGenerator}: generated pure Microsoft KQL query and
 * stored function DDL, typed input/output column maps, and any diagnostic
 * reasons if a decision could not be lowered natively.
 */
public record DmnKqlGeneratorResult(Map<String, String> kqlFiles, Map<String, String> inputColumns,
		Map<String, String> outputColumns, KqlOutputMode outputMode) {

	public static final String TABULAR_QUERY_FILE = "AllDecisions.kql";
	public static final String STORED_FUNCTION_FILE = "CreateFunction.kql";

	public DmnKqlGeneratorResult {
		kqlFiles = Map.copyOf(Objects.requireNonNull(kqlFiles, "kqlFiles"));
		inputColumns = Map.copyOf(Objects.requireNonNull(inputColumns, "inputColumns"));
		outputColumns = Map.copyOf(Objects.requireNonNull(outputColumns, "outputColumns"));
		Objects.requireNonNull(outputMode, "outputMode");
	}

	/**
	 * Returns the primary KQL artifact matching the requested
	 * {@link #outputMode()}.
	 */
	public String primaryKql() {
		return outputMode == KqlOutputMode.STORED_FUNCTION ? storedFunctionDdl() : tabularQuery();
	}

	public String tabularQuery() {
		return kqlFiles.get(TABULAR_QUERY_FILE);
	}

	public String storedFunctionDdl() {
		return kqlFiles.get(STORED_FUNCTION_FILE);
	}
}
