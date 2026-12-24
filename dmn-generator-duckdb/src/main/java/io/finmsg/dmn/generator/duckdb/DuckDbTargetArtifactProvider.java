package io.finmsg.dmn.generator.duckdb;

import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import io.finmsg.dmn.ir.spi.DmnTargetArtifactProvider;
import java.util.Locale;
import java.util.Map;

/**
 * {@link java.util.ServiceLoader} provider exposing native DuckDB SQL
 * generation to {@code dmnc compile --target duckdb}, LSP
 * {@code dmn/previewTarget}, and MCP {@code dmn_preview_target}.
 */
public final class DuckDbTargetArtifactProvider implements DmnTargetArtifactProvider {

	@Override
	public String targetId() {
		return "duckdb";
	}

	@Override
	public String defaultFileExtension() {
		return ".sql";
	}

	@Override
	public String generateArtifact(RuntimeOptimizedModel optimizedModel, Map<Integer, String> slotNames,
			Map<String, String> options) {
		String inputTable = options.getOrDefault("inputTable", DmnDuckDbGeneratorOptions.DEFAULT_INPUT_RELATION);
		String mode = options.getOrDefault("mode", "cte").trim().toLowerCase(Locale.ROOT);
		DmnDuckDbGeneratorOptions genOpts = DmnDuckDbGeneratorOptions.of(inputTable, slotNames);
		DmnDuckDbGeneratorResult result = new DmnDuckDbGenerator().generate(optimizedModel, genOpts);
		if ("view".equals(mode) || "ddl".equals(mode)) {
			return result.viewDdlSql();
		}
		return result.allDecisionsSql();
	}
}
