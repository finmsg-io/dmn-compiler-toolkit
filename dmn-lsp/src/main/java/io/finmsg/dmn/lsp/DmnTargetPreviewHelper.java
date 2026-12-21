package io.finmsg.dmn.lsp;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.fixture.DmnTargetPreflight;
import io.finmsg.dmn.ir.spi.DmnTargetArtifactProvider;
import java.util.*;

/**
 * Shared {@link ServiceLoader}-backed target code preview helper for
 * {@code dmn/previewTarget} (LSP) and {@code dmn_preview_target} (MCP)
 * ({@code DEVX-17}).
 */
final class DmnTargetPreviewHelper {

	private static final Set<String> SUPPORTED_PREVIEW_TARGETS = Set.of("kql", "sparksql", "flinksql");

	private DmnTargetPreviewHelper() {
	}

	static String normalizeTarget(String rawTarget) {
		if (rawTarget == null || rawTarget.isBlank()) {
			return "kql";
		}
		String lower = rawTarget.trim().toLowerCase(Locale.ROOT);
		return switch (lower) {
			case "spark", "spark-sql" -> "sparksql";
			case "flink", "flink-sql" -> "flinksql";
			default -> lower;
		};
	}

	static Map<String, Object> preview(DmnCompiledModel model, String rawTarget, String mode, String inputTable) {
		String target = normalizeTarget(rawTarget);
		if (!SUPPORTED_PREVIEW_TARGETS.contains(target)) {
			return Map.of("ok", false, "available", false, "target", target, "error",
					"Unsupported preview target '" + rawTarget + "'. Supported targets: kql, sparksql, flinksql");
		}

		DmnTargetPreflight.PreflightReport preflight = DmnTargetPreflight.check(model, target);
		List<Map<String, Object>> warningMaps = new ArrayList<>(preflight.warnings().size());
		for (var w : preflight.warnings()) {
			Map<String, Object> wm = new LinkedHashMap<>();
			wm.put("code", w.code());
			wm.put("decision", w.decisionName());
			wm.put("message", w.message());
			warningMaps.add(wm);
		}
		Map<String, Object> preflightMap = new LinkedHashMap<>();
		preflightMap.put("target", target);
		preflightMap.put("compatible", preflight.compatible());
		preflightMap.put("warningCount", warningMaps.size());
		preflightMap.put("warnings", warningMaps);

		DmnTargetArtifactProvider matched = null;
		List<String> availableTargets = new ArrayList<>();
		for (DmnTargetArtifactProvider provider : ServiceLoader.load(DmnTargetArtifactProvider.class)) {
			availableTargets.add(provider.targetId());
			if (target.equalsIgnoreCase(provider.targetId())) {
				matched = provider;
			}
		}

		if (matched == null) {
			String moduleHint = switch (target) {
				case "kql" -> "io.finmsg.dmn:dmn-generator-kql";
				case "sparksql" -> "io.finmsg.dmn:dmn-generator-sparksql";
				case "flinksql" -> "io.finmsg.dmn:dmn-generator-flinksql";
				default -> "io.finmsg.dmn:dmn-generator-" + target;
			};
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("ok", false);
			out.put("available", false);
			out.put("target", target);
			out.put("availableTargets", availableTargets);
			out.put("preflight", preflightMap);
			out.put("cliCommand", "dmnc compile <model.decision> --target " + target);
			out.put("error", "No live preview provider for '" + target + "' on classpath. Add " + moduleHint
					+ " to enable live " + target.toUpperCase(Locale.ROOT) + " preview.");
			return out;
		}

		Map<Integer, String> slotNames = new LinkedHashMap<>();
		model.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
		model.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

		Map<String, String> opts = new LinkedHashMap<>();
		if (mode != null && !mode.isBlank()) {
			opts.put("mode", mode.trim());
		}
		if (inputTable != null && !inputTable.isBlank()) {
			opts.put("inputTable", inputTable.trim());
		}
		if (model.modelName() != null && !model.modelName().isBlank()) {
			opts.put("modelName", model.modelName());
		}
		if (model.namespace() != null && !model.namespace().isBlank()) {
			opts.put("modelNamespace", model.namespace());
		}

		try {
			String code = matched.generateArtifact(model.optimizedModel(), slotNames, opts);
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("ok", true);
			out.put("available", true);
			out.put("target", target);
			out.put("language", "kql".equals(target) ? "kql" : "sql");
			out.put("extension", matched.defaultFileExtension());
			out.put("code", code);
			out.put("bytes", code.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
			out.put("availableTargets", availableTargets);
			out.put("preflight", preflightMap);
			return out;
		} catch (RuntimeException ex) {
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("ok", false);
			out.put("available", true);
			out.put("target", target);
			out.put("preflight", preflightMap);
			out.put("error", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
			return out;
		}
	}
}
