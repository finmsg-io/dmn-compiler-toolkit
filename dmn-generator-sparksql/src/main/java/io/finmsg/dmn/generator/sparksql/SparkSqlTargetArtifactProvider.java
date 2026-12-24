package io.finmsg.dmn.generator.sparksql;

import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import io.finmsg.dmn.ir.spi.DmnTargetArtifactProvider;
import java.util.Map;

/**
 * {@link java.util.ServiceLoader} provider exposing Apache Spark SQL pure-CTE
 * generation to {@code dmnc compile --target sparksql}, LSP
 * {@code dmn/previewTarget}, and MCP {@code dmn_preview_target}.
 */
public final class SparkSqlTargetArtifactProvider implements DmnTargetArtifactProvider {

	@Override
	public String targetId() {
		return "sparksql";
	}

	@Override
	public String defaultFileExtension() {
		return ".sql";
	}

	@Override
	public String generateArtifact(RuntimeOptimizedModel optimizedModel, Map<Integer, String> slotNames,
			Map<String, String> options) {
		String inputTable = options.getOrDefault("inputTable", "input_table");
		DmnSparkSqlGeneratorOptions genOpts = DmnSparkSqlGeneratorOptions.of(inputTable, slotNames);
		DmnSparkSqlGeneratorResult result = new DmnSparkSqlGenerator().generate(optimizedModel, genOpts);
		String primary = result.sqlFiles().get("AllDecisions.sql");
		if (primary != null) {
			return primary;
		}
		return result.sqlFiles().values().stream().findFirst().orElse("");
	}
}
