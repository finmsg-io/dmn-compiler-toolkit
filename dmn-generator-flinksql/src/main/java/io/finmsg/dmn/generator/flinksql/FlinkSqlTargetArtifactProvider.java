package io.finmsg.dmn.generator.flinksql;

import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import io.finmsg.dmn.ir.spi.DmnTargetArtifactProvider;
import java.util.Locale;
import java.util.Map;

/**
 * {@link java.util.ServiceLoader} provider exposing Apache Flink SQL pure-CTE
 * generation to {@code dmnc compile --target flinksql}, LSP
 * {@code dmn/previewTarget}, and MCP {@code dmn_preview_target}.
 */
public final class FlinkSqlTargetArtifactProvider implements DmnTargetArtifactProvider {

	@Override
	public String targetId() {
		return "flinksql";
	}

	@Override
	public String defaultFileExtension() {
		return ".sql";
	}

	@Override
	public String generateArtifact(RuntimeOptimizedModel optimizedModel, Map<Integer, String> slotNames,
			Map<String, String> options) {
		String inputTable = options.getOrDefault("inputTable", "input_stream");
		String modeRaw = options.getOrDefault("mode", "cte").trim().toLowerCase(Locale.ROOT);
		DmnFlinkSqlGeneratorOptions genOpts = "compact".equals(modeRaw)
				? DmnFlinkSqlGeneratorOptions.autoCompactDecimal(optimizedModel, inputTable, slotNames)
				: DmnFlinkSqlGeneratorOptions.pureCte(inputTable, slotNames);
		DmnFlinkSqlGeneratorResult result = new DmnFlinkSqlGenerator().generate(optimizedModel, genOpts);
		if ("ddl".equals(modeRaw) && result.schemaDdlSql() != null) {
			return result.schemaDdlSql();
		}
		if (result.allDecisionsSql() != null) {
			return result.allDecisionsSql();
		}
		return result.sqlFiles().values().stream().findFirst().orElse("");
	}
}
