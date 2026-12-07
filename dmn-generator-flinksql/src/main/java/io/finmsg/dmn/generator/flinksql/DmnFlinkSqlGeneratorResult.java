package io.finmsg.dmn.generator.flinksql;

import java.util.Map;
import java.util.Objects;
import org.apache.flink.table.api.TableEnvironment;

/**
 * Output of {@link DmnFlinkSqlGenerator}: generated Apache Flink SQL CTE
 * queries, DDL, optional append-only streaming {@code INSERT INTO} enrichment
 * job, per-decision routing metadata, and optional hybrid
 * {@link FlinkSqlDecisionFunction}s.
 */
public record DmnFlinkSqlGeneratorResult(Map<String, String> sqlFiles, Map<String, String> inputColumns,
		Map<String, String> outputColumns, Map<String, FlinkSqlDecisionFunction> functions,
		Map<Integer, DecisionRoute> routes) {

	public enum DecisionRoute {
		NATIVE, FALLBACK
	}

	public DmnFlinkSqlGeneratorResult {
		sqlFiles = Map.copyOf(Objects.requireNonNull(sqlFiles, "sqlFiles"));
		inputColumns = Map.copyOf(Objects.requireNonNull(inputColumns, "inputColumns"));
		outputColumns = Map.copyOf(Objects.requireNonNull(outputColumns, "outputColumns"));
		functions = Map.copyOf(Objects.requireNonNull(functions, "functions"));
		routes = Map.copyOf(Objects.requireNonNull(routes, "routes"));
	}

	/**
	 * Registers any hybrid fallback ScalarFunctions on the target Flink
	 * TableEnvironment.
	 */
	public void registerFunctions(TableEnvironment env) {
		Objects.requireNonNull(env, "env");
		functions.forEach(env::createTemporarySystemFunction);
	}

	public boolean allNative() {
		return routes.values().stream().allMatch(r -> r == DecisionRoute.NATIVE);
	}

	public String allDecisionsSql() {
		return sqlFiles.get("AllDecisions.sql");
	}

	public String schemaDdlSql() {
		return sqlFiles.get("SchemaDdl.sql");
	}

	public String enrichmentJobSql() {
		return sqlFiles.get("EnrichmentJob.sql");
	}
}
