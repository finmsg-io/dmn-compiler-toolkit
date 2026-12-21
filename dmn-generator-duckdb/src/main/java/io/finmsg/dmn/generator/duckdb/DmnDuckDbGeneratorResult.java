package io.finmsg.dmn.generator.duckdb;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Generated native DuckDB SQL bundle produced by {@link DmnDuckDbGenerator}.
 */
public final class DmnDuckDbGeneratorResult {

	public static final String ALL_DECISIONS_SQL_FILE = "AllDecisions.sql";
	public static final String VIEW_DDL_SQL_FILE = "DecisionsView.sql";

	private final Map<String, String> sqlFiles;
	private final Map<String, String> inputColumns;
	private final Map<String, String> outputColumns;

	public DmnDuckDbGeneratorResult(Map<String, String> sqlFiles, Map<String, String> inputColumns,
			Map<String, String> outputColumns) {
		this.sqlFiles = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(sqlFiles, "sqlFiles")));
		this.inputColumns = Collections
				.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(inputColumns, "inputColumns")));
		this.outputColumns = Collections
				.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(outputColumns, "outputColumns")));
	}

	public Map<String, String> sqlFiles() {
		return sqlFiles;
	}

	public String allDecisionsSql() {
		return sqlFiles.get(ALL_DECISIONS_SQL_FILE);
	}

	public String viewDdlSql() {
		return sqlFiles.get(VIEW_DDL_SQL_FILE);
	}

	public Map<String, String> inputColumns() {
		return inputColumns;
	}

	public Map<String, String> outputColumns() {
		return outputColumns;
	}
}
