package io.finmsg.dmn.generator.kql;

import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import io.finmsg.dmn.ir.spi.DmnTargetArtifactProvider;
import java.util.Locale;
import java.util.Map;

/**
 * {@link java.util.ServiceLoader} provider exposing Microsoft KQL generation to
 * {@code dmnc compile --target kql}.
 */
public final class KqlTargetArtifactProvider implements DmnTargetArtifactProvider {

	@Override
	public String targetId() {
		return "kql";
	}

	@Override
	public String defaultFileExtension() {
		return ".kql";
	}

	@Override
	public String generateArtifact(RuntimeOptimizedModel optimizedModel, Map<Integer, String> slotNames,
			Map<String, String> options) {
		String modeRaw = options.getOrDefault("mode", "tabular").trim().toLowerCase(Locale.ROOT);
		String inputTable = options.getOrDefault("inputTable", DmnKqlGeneratorOptions.DEFAULT_INPUT_TABLE);
		String functionName = options.get("functionName");
		String modelName = options.get("modelName");
		String modelNamespace = options.get("modelNamespace");
		String sha256 = options.get("dmnirSha256");

		DmnKqlGeneratorOptions genOpts;
		if ("function".equals(modeRaw) || "stored_function".equals(modeRaw)) {
			String fn = (functionName != null && !functionName.isBlank())
					? functionName
					: KqlTypeMapper.sanitizeFunctionName(modelName);
			genOpts = DmnKqlGeneratorOptions.storedFunction(fn, slotNames);
		} else {
			genOpts = DmnKqlGeneratorOptions.tabularQuery(inputTable, slotNames);
		}
		genOpts = genOpts.withMetadata(modelName, modelNamespace, sha256);
		DmnKqlGeneratorResult result = new DmnKqlGenerator().generate(optimizedModel, genOpts);
		return result.primaryKql();
	}
}
