package io.finmsg.dmn.lsp;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.cli.DmnDslTestRunner;
import io.finmsg.dmn.compiler.cli.DmnScenarioSynthesizer;
import io.finmsg.dmn.compiler.diff.DmnPolicyDiff;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarDmnExporter;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarProducer;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher;
import io.finmsg.dmn.compiler.fixture.DmnFixture;
import io.finmsg.dmn.compiler.fixture.DmnTableHealthVerifierProvider;
import io.finmsg.dmn.compiler.fixture.DmnThresholdCalibratorProvider;
import io.finmsg.dmn.compiler.fixture.DmnFixtureException;
import io.finmsg.dmn.compiler.fixture.DmnFixtureLoader;
import io.finmsg.dmn.compiler.fixture.DmnOutcomeStatus;
import io.finmsg.dmn.compiler.fixture.DmnValueCodec;
import io.finmsg.dmn.compiler.importer.DmnKqlImporter;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import io.finmsg.dmn.frontend.dsl.DmnDslDiagnostic;
import io.finmsg.dmn.frontend.dsl.DmnDslEmitter;
import io.finmsg.dmn.frontend.dsl.DmnDslParseException;
import io.finmsg.dmn.frontend.dsl.DmnDslReader;
import io.finmsg.dmn.frontend.xml.dmn.DmnVersion;
import io.finmsg.dmn.frontend.xml.dmn.DmnXmlReader;
import io.finmsg.dmn.model.Definitions;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/**
 * Pure-Java, zero-dependency Model Context Protocol (MCP) stdio JSON-RPC 2.0
 * server ({@code R15-01} / {@code IDEA-014} Phase 1).
 *
 * <p>
 * Security &amp; sandboxing guardrails:
 * <ul>
 * <li>All file reads and writes are strictly confined to {@code workspaceRoot};
 * path traversal ({@code ..}) or out-of-workspace absolute paths are rejected
 * before touching disk.</li>
 * <li>Default mode is <strong>read-only</strong> ({@code allowWrite = false}):
 * {@code dmn_check}, {@code dmn_format}, {@code dmn_test},
 * {@code dmn_drg_graph}, and in-memory {@code dmn_compile_dmnir} /
 * {@code dmn_export_dmn_xml} execute without mutating the filesystem.</li>
 * <li>Writing compiled {@code .dmnir} or exported {@code .dmn} XML files to
 * disk requires explicit {@code --allow-write} opt-in and still enforces
 * workspace-root containment.</li>
 * </ul>
 */
public final class DmnMcpServer {

	public static final String PROTOCOL_VERSION = "2025-03-26";
	private static final Set<String> SUPPORTED_PROTOCOL_VERSIONS = Set.of("2025-03-26", "2024-11-05");
	private static final long MAX_INPUT_BYTES = 4L * 1024L * 1024L;
	private static final int MAX_RESOURCE_ENTRIES = 256;
	private static final int MAX_RESOURCE_DEPTH = 8;

	public static final String TOOL_CHECK = "dmn_check";
	public static final String TOOL_FORMAT = "dmn_format";
	public static final String TOOL_TEST = "dmn_test";
	public static final String TOOL_EVALUATE = "dmn_evaluate";
	public static final String TOOL_DIFF_POLICY = "dmn_diff_policy";
	public static final String TOOL_DRG_GRAPH = "dmn_drg_graph";
	public static final String TOOL_COMPILE_DMNIR = "dmn_compile_dmnir";
	public static final String TOOL_EXPORT_DMN_XML = "dmn_export_dmn_xml";
	public static final String TOOL_SYNTHESIZE_SCENARIOS = "dmn_synthesize_scenarios";
	public static final String TOOL_CONVERT_TO_DECISION = "dmn_convert_to_decision";
	public static final String TOOL_LIST_MODELS = "dmn_list_models";
	public static final String TOOL_WORKBENCH = "dmn_workbench";
	public static final String TOOL_PROVE_TABLE_HEALTH = "dmn_prove_table_health";
	public static final String TOOL_CALIBRATE_THRESHOLDS = "dmn_calibrate_thresholds";
	public static final String TOOL_PREVIEW_TARGET = "dmn_preview_target";
	public static final String TOOL_COUNTERFACTUAL = "dmn_counterfactual";
	public static final String TOOL_IMPORT_KQL = "dmn_import_kql";

	public static final String WORKBENCH_UI_URI = "ui://dmn/workbench.html";
	public static final String MCP_APP_MIME_TYPE = "text/html;profile=mcp-app";
	private static final String WORKBENCH_RESOURCE_PATH = "/io/finmsg/dmn/lsp/workbench.html";
	private static final Set<String> IGNORED_DIRS = Set.of("target", "node_modules", "site", ".git", ".idea", ".vscode",
			"tmp", "output", "zips", "build", "dist", "__pycache__");

	private final InputStream in;
	private final OutputStream out;
	private final Path workspaceRoot;
	private final boolean allowWrite;
	private final DmnCompiler compiler = new DmnCompiler();
	private final DmnDslReader dslReader = new DmnDslReader();
	private final DmnDslTestRunner testRunner = new DmnDslTestRunner();
	private final DmnScenarioSynthesizer scenarioSynthesizer = new DmnScenarioSynthesizer();

	public DmnMcpServer(InputStream in, OutputStream out, Path workspaceRoot, boolean allowWrite) {
		this.in = Objects.requireNonNull(in, "in");
		this.out = Objects.requireNonNull(out, "out");
		Path normalized = Objects.requireNonNull(workspaceRoot, "workspaceRoot").toAbsolutePath().normalize();
		if (Files.exists(normalized)) {
			try {
				normalized = normalized.toRealPath();
			} catch (IOException ignored) {
				// Keep normalized absolute path if real path cannot be resolved.
			}
		}
		this.workspaceRoot = normalized;
		this.allowWrite = allowWrite;
	}

	/**
	 * Runs the newline-delimited JSON-RPC 2.0 stdio message loop until EOF.
	 */
	public int run() throws IOException {
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				String trimmed = line.trim();
				if (trimmed.isEmpty()) {
					continue;
				}
				Map<String, Object> msg;
				try {
					msg = JsonCodec.parseObject(trimmed);
				} catch (Exception e) {
					sendError(null, -32700, "Parse error: " + e.getMessage());
					continue;
				}
				String method = (String) msg.get("method");
				Object id = msg.get("id");
				@SuppressWarnings("unchecked")
				Map<String, Object> params = (Map<String, Object>) msg.get("params");
				if (method == null) {
					continue;
				}
				handleMessage(method, id, params);
			}
		}
		return 0;
	}

	private void handleMessage(String method, Object id, Map<String, Object> params) throws IOException {
		switch (method) {
			case "initialize" -> sendResult(id, buildInitializeResult(params));
			case "notifications/initialized", "initialized", "notifications/cancelled" -> {
				// No-op notification
			}
			case "ping" -> sendResult(id, Map.of());
			case "tools/list" -> sendResult(id, Map.of("tools", buildToolSchemas()));
			case "tools/call" -> handleToolsCall(id, params);
			case "resources/list" -> sendResult(id, Map.of("resources", listWorkspaceResources()));
			case "resources/read" -> handleResourcesRead(id, params);
			case "prompts/list" -> sendResult(id, Map.of("prompts", buildPromptSchemas()));
			case "prompts/get" -> handlePromptsGet(id, params);
			default -> {
				if (id != null) {
					sendError(id, -32601, "Method not found: " + method);
				}
			}
		}
	}

	@SuppressWarnings("unchecked")
	private void handleToolsCall(Object id, Map<String, Object> params) throws IOException {
		if (params == null || !(params.get("name") instanceof String toolName)) {
			sendError(id, -32602, "Missing tool name in tools/call");
			return;
		}
		Map<String, Object> args = params.get("arguments") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
		try {
			Map<String, Object> payload = switch (toolName) {
				case TOOL_CHECK -> runCheck(args);
				case TOOL_FORMAT -> runFormat(args);
				case TOOL_TEST -> runTest(args);
				case TOOL_EVALUATE -> runEvaluate(args);
				case TOOL_DIFF_POLICY -> runDiffPolicy(args);
				case TOOL_DRG_GRAPH -> runDrgGraph(args);
				case TOOL_COMPILE_DMNIR -> runCompileDmnIr(args);
				case TOOL_EXPORT_DMN_XML -> runExportDmnXml(args);
				case TOOL_SYNTHESIZE_SCENARIOS -> runSynthesizeScenarios(args);
				case TOOL_CONVERT_TO_DECISION -> runConvertToDecision(args);
				case TOOL_LIST_MODELS -> runListModels();
				case TOOL_WORKBENCH -> runWorkbench(args);
				case TOOL_PROVE_TABLE_HEALTH -> runProveTableHealth(args);
				case TOOL_CALIBRATE_THRESHOLDS -> runCalibrateThresholds(args);
				case TOOL_PREVIEW_TARGET -> runPreviewTarget(args);
				case TOOL_COUNTERFACTUAL -> runCounterfactual(args);
				case TOOL_IMPORT_KQL -> runImportKql(args);
				default -> {
					sendError(id, -32602, "Unknown MCP tool: " + toolName);
					yield null;
				}
			};
			if (payload != null) {
				sendResult(id, toolSuccess(payload));
			}
		} catch (SecurityException se) {
			sendResult(id, toolError("SANDBOX_VIOLATION", se.getMessage()));
		} catch (DmnFixtureException fe) {
			Map<String, Object> errPayload = new LinkedHashMap<>();
			errPayload.put("ok", false);
			errPayload.put("outcomeSchema", DmnOutcomeStatus.SCHEMA_VERSION);
			errPayload.put("outcome", DmnOutcomeStatus.MALFORMED_FIXTURE_OR_USAGE.code());
			errPayload.put("errorCode", DmnOutcomeStatus.MALFORMED_FIXTURE_OR_USAGE.code());
			errPayload.put("error", fe.getMessage());
			Map<String, Object> detail = new LinkedHashMap<>();
			detail.put("file", fe.file());
			fe.recordIndex().ifPresent(idx -> detail.put("recordIndex", idx));
			detail.put("fieldPath", fe.fieldPath());
			errPayload.put("fixtureError", detail);
			Map<String, Object> res = new LinkedHashMap<>();
			res.put("content", List.of(Map.of("type", "text", "text", JsonCodec.stringify(errPayload))));
			res.put("structuredContent", errPayload);
			res.put("isError", true);
			sendResult(id, res);
		} catch (Exception e) {
			sendResult(id,
					toolError("TOOL_ERROR", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
		}
	}

	private Map<String, Object> runCheck(Map<String, Object> args) throws IOException {
		LoadedInput input = loadInput(args);
		try {
			DmnCompilationResult compiled = compiler.compile(input.source(), input.resolver(),
					DmnCompilerOptions.optimized());
			List<Map<String, Object>> diags = new ArrayList<>();
			for (DmnCompilerDiagnostic d : compiled.diagnostics()) {
				Map<String, Object> m = new LinkedHashMap<>();
				m.put("severity", d.severity().name());
				m.put("code", d.code());
				m.put("phase", d.phase().name());
				m.put("message", d.message());
				m.put("sourceId", d.origin().sourceId().uri().toString());
				d.origin().span().ifPresent(sp -> {
					m.put("startLine", sp.startLine());
					m.put("startColumn", sp.startColumn());
					m.put("endLine", sp.endLine());
					m.put("endColumn", sp.endColumn());
				});
				diags.add(m);
			}
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("ok", compiled.isSuccess());
			out.put("modelCount", compiled.loadedModels().models().size());
			out.put("diagnostics", diags);
			return out;
		} catch (DmnDslParseException pe) {
			return parseFailurePayload(input.uri(), pe);
		} catch (DmnModelLoadException le) {
			if (le.getCause() instanceof DmnDslParseException pe) {
				return parseFailurePayload(input.uri(), pe);
			}
			Map<String, Object> diag = new LinkedHashMap<>();
			diag.put("severity", "ERROR");
			diag.put("code", "MODEL_LOAD_ERROR");
			diag.put("phase", "LOAD");
			diag.put("message", le.getMessage() == null ? le.getClass().getSimpleName() : le.getMessage());
			diag.put("sourceId", input.uri());
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("ok", false);
			out.put("modelCount", 0);
			out.put("diagnostics", List.of(diag));
			return out;
		}
	}

	private static Map<String, Object> parseFailurePayload(String sourceId, DmnDslParseException pe) {
		List<Map<String, Object>> diags = new ArrayList<>();
		for (DmnDslDiagnostic d : pe.diagnostics()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("severity", "ERROR");
			m.put("code", d.code());
			m.put("phase", "PARSE");
			m.put("message", d.message());
			m.put("sourceId", sourceId);
			m.put("startLine", d.span().startLine());
			m.put("startColumn", d.span().startColumn());
			m.put("endLine", d.span().endLine());
			m.put("endColumn", d.span().endColumn());
			diags.add(m);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", false);
		out.put("modelCount", 0);
		out.put("diagnostics", diags);
		return out;
	}

	private Map<String, Object> runFormat(Map<String, Object> args) throws IOException {
		LoadedInput input = loadInput(args);
		String formatted = dslReader.format(input.text());
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("formatted", formatted);
		return out;
	}

	private Map<String, Object> runTest(Map<String, Object> args) throws IOException {
		LoadedInput input = loadInput(args);
		DmnDslTestRunner.TestReport report = testRunner.run(input.source(), input.resolver());
		List<Map<String, Object>> results = new ArrayList<>();
		for (var r : report.results()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("testName", r.testName());
			m.put("passed", r.passed());
			m.put("failures", r.failures());
			results.add(m);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", report.allPassed());
		out.put("passed", report.passed());
		out.put("failed", report.failed());
		out.put("total", report.total());
		out.put("results", results);
		return out;
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> runEvaluate(Map<String, Object> args) throws IOException {
		LoadedInput input = loadInput(args);
		DmnCompilationResult compiled = compiler.compile(input.source(), input.resolver(),
				DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			throw new IllegalArgumentException("Model failed to compile: " + compiled.diagnostics());
		}
		DmnCompiledModel model = compiled.compiledModel().orElseThrow();
		Map<String, Object> rawInputs = args.get("inputs") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
		Map<String, Object> feelInputs = new LinkedHashMap<>();
		for (var e : rawInputs.entrySet()) {
			feelInputs.put(e.getKey(), toFeelValue(e.getValue()));
		}
		String decisionName = stringArg(args, "decision");
		boolean includeTrace = Boolean.TRUE.equals(args.get("trace"));
		Map<String, Object> results = new LinkedHashMap<>();
		List<Map<String, Object>> traceList = null;
		if (includeTrace) {
			DmnNamedTracedResult traced = model.evaluateWithTrace(feelInputs);
			if (decisionName != null && !decisionName.isBlank()) {
				if (!model.decisionSlots().containsKey(decisionName)) {
					throw new IllegalArgumentException(
							"Unknown decision '" + decisionName + "'. Available: " + model.decisionSlots().keySet());
				}
				results.put(decisionName, toJsonValue(traced.outputs().get(decisionName)));
			} else {
				traced.outputs().forEach((name, val) -> results.put(name, toJsonValue(val)));
			}
			traceList = new ArrayList<>();
			for (DmnNamedDecisionTrace dt : traced.decisions()) {
				Map<String, Object> entry = new LinkedHashMap<>();
				entry.put("decision", dt.decisionName());
				entry.put("decisionId", dt.decisionId());
				entry.put("overridden", dt.overridden());
				entry.put("result", toJsonValue(dt.result()));
				entry.put("evaluatedDependencies", dt.evaluatedDependencies());
				dt.hitPolicy().ifPresent(hp -> entry.put("hitPolicy", hp.name()));
				entry.put("matchedRuleIds", dt.matchedRuleIds());
				entry.put("selectedRuleIds", dt.selectedRuleIds());
				entry.put("usedDefaultOutput", dt.usedDefaultOutput());
				traceList.add(entry);
			}
		} else if (decisionName != null && !decisionName.isBlank()) {
			if (!model.decisionSlots().containsKey(decisionName)) {
				throw new IllegalArgumentException(
						"Unknown decision '" + decisionName + "'. Available: " + model.decisionSlots().keySet());
			}
			results.put(decisionName, toJsonValue(model.evaluateDecision(decisionName, feelInputs)));
		} else {
			for (String name : model.decisionSlots().keySet()) {
				results.put(name, toJsonValue(model.evaluateDecision(name, feelInputs)));
			}
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("modelName", model.modelName());
		out.put("results", results);
		if (traceList != null) {
			out.put("trace", traceList);
		}
		return out;
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> runDiffPolicy(Map<String, Object> args) throws IOException {
		String baselinePath = stringArg(args, "baselinePath");
		String candidatePath = stringArg(args, "candidatePath");
		if (baselinePath == null || baselinePath.isBlank() || candidatePath == null || candidatePath.isBlank()) {
			throw new IllegalArgumentException("dmn_diff_policy requires both 'baselinePath' and 'candidatePath'");
		}
		LoadedInput baseInput = loadInput(Map.of("path", baselinePath));
		LoadedInput candInput = loadInput(Map.of("path", candidatePath));
		DmnCompilationResult baseCompiled = compiler.compile(baseInput.source(), baseInput.resolver(),
				DmnCompilerOptions.optimized());
		if (!baseCompiled.isSuccess()) {
			throw new IllegalArgumentException("Baseline model failed to compile: " + baseCompiled.diagnostics());
		}
		DmnCompilationResult candCompiled = compiler.compile(candInput.source(), candInput.resolver(),
				DmnCompilerOptions.optimized());
		if (!candCompiled.isSuccess()) {
			throw new IllegalArgumentException("Candidate model failed to compile: " + candCompiled.diagnostics());
		}

		DmnFixture fixture;
		if (args.get("dataset") != null) {
			fixture = DmnFixtureLoader.fromParsedObject(args.get("dataset"), "<inline-dataset>");
		} else {
			String datasetPath = stringArg(args, "datasetPath");
			if (datasetPath == null || datasetPath.isBlank()) {
				throw new IllegalArgumentException("dmn_diff_policy requires either 'dataset' or 'datasetPath'");
			}
			Path resolved = workspaceRoot.resolve(datasetPath).normalize();
			if (!resolved.startsWith(workspaceRoot)) {
				throw new SecurityException("Path escapes workspace root: " + datasetPath);
			}
			assertRealPathWithinWorkspace(resolved, datasetPath);
			fixture = DmnFixtureLoader.parse(Files.readString(resolved, StandardCharsets.UTF_8), datasetPath);
		}

		List<DmnPolicyDiff.ReplayCase> cases = fixture.toReplayCases();

		DmnPolicyDiff.Report report = DmnPolicyDiff.compare(baseCompiled.compiledModel().orElseThrow(),
				candCompiled.compiledModel().orElseThrow(), cases);

		List<Map<String, Object>> caseOut = new ArrayList<>(report.cases().size());
		for (DmnPolicyDiff.CaseResult cr : report.cases()) {
			Map<String, Object> c = new LinkedHashMap<>();
			c.put("caseId", cr.caseId());
			c.put("status", cr.status().name());
			cr.baselineError().ifPresent(err -> c.put("baselineError", err));
			cr.candidateError().ifPresent(err -> c.put("candidateError", err));
			List<Map<String, Object>> deltas = new ArrayList<>(cr.decisionDeltas().size());
			for (DmnPolicyDiff.DecisionDelta d : cr.decisionDeltas()) {
				Map<String, Object> dm = new LinkedHashMap<>();
				dm.put("decision", d.decisionName());
				dm.put("baselineValue", toJsonValue(d.baselineValue()));
				dm.put("candidateValue", toJsonValue(d.candidateValue()));
				dm.put("outputChanged", d.outputChanged());
				dm.put("traceChanged", d.traceChanged());
				dm.put("baselineMatchedRules", d.baselineMatchedRules());
				dm.put("candidateMatchedRules", d.candidateMatchedRules());
				dm.put("baselineSelectedRules", d.baselineSelectedRules());
				dm.put("candidateSelectedRules", d.candidateSelectedRules());
				dm.put("baselineDependencies", d.baselineDependencies());
				dm.put("candidateDependencies", d.candidateDependencies());
				deltas.add(dm);
			}
			c.put("deltas", deltas);
			caseOut.add(c);
		}

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("outcomeSchema", DmnOutcomeStatus.SCHEMA_VERSION);
		out.put("outcome",
				report.errorCases() > 0
						? DmnOutcomeStatus.REGRESSION_OR_TEST_FAILURE.code()
						: DmnOutcomeStatus.OK.code());
		out.put("fixtureSchema", fixture.schemaVersion());
		out.put("totalCases", report.totalCases());
		out.put("unchangedCases", report.unchangedCases());
		out.put("outputChangedCases", report.outputChangedCases());
		out.put("traceChangedOnlyCases", report.traceChangedOnlyCases());
		out.put("errorCases", report.errorCases());
		out.put("scopeDisclaimer", report.scopeDisclaimer());
		out.put("cases", caseOut);
		return out;
	}

	private static Object toFeelValue(Object value) {
		return DmnValueCodec.decode(value, "$");
	}

	private static Object toJsonValue(Object value) {
		return DmnValueCodec.toExactJsonObject(value);
	}

	private Map<String, Object> runDrgGraph(Map<String, Object> args) throws IOException {
		LoadedInput input = loadInput(args);
		String dslText = input.text();
		String drgUri = input.uri();
		if (looksLikeDmnXml(drgUri, dslText)) {
			Definitions defs = new DmnXmlReader().read(dslText.getBytes(StandardCharsets.UTF_8));
			dslText = DmnDslEmitter.emit(defs, DmnMcpServer::rewriteDmnExtToDecision);
			drgUri = rewriteDmnExtToDecision(drgUri);
		}
		DmnLspWorkspace ws = new DmnLspWorkspace();
		ws.open(drgUri, 1, dslText);
		DmnLspWorkspace.DrgGraph graph = ws.drgGraph(drgUri, () -> false)
				.orElseThrow(() -> new IllegalArgumentException("Unable to parse model for DRG graph"));
		List<Map<String, Object>> nodes = new ArrayList<>();
		for (var n : graph.nodes()) {
			Map<String, Object> nm = new LinkedHashMap<>();
			nm.put("id", n.id());
			nm.put("name", n.name());
			nm.put("kind", n.kind());
			nm.put("typeRef", n.typeRef());
			if (n.importAlias() != null) {
				nm.put("importAlias", n.importAlias());
			}
			nm.put("uri", n.uri());
			nm.put("range", DmnLspWorkspace.toRangeMap(n.range()));
			nodes.add(nm);
		}
		List<Map<String, Object>> edges = new ArrayList<>();
		for (var e : graph.edges()) {
			edges.add(Map.of("from", e.from(), "to", e.to(), "kind", e.kind()));
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("modelName", graph.modelName());
		out.put("namespace", graph.namespace());
		out.put("mermaid", graph.mermaid());
		out.put("nodes", nodes);
		out.put("edges", edges);
		out.put("dslSource", dslText);
		return out;
	}

	private Map<String, Object> runCompileDmnIr(Map<String, Object> args) throws IOException {
		LoadedInput input = loadInput(args);
		DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrScalarProducer().produce(input.source(),
				input.resolver());
		byte[] bytes = verified.canonicalBytes();
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("bytes", bytes.length);
		out.put("sha256", verified.sha256());

		String outPathStr = stringArg(args, "outPath");
		if (outPathStr != null && !outPathStr.isBlank()) {
			requireWriteEnabled("dmn_compile_dmnir");
			Path target = resolveSandboxedPath(outPathStr);
			if (target.getParent() != null) {
				Files.createDirectories(target.getParent());
			}
			Files.write(target, bytes);
			out.put("written", true);
			out.put("outputPath", workspaceRoot.relativize(target).toString().replace('\\', '/'));
		} else {
			out.put("written", false);
		}
		return out;
	}

	private Map<String, Object> runExportDmnXml(Map<String, Object> args) throws IOException {
		LoadedInput input = loadInput(args);
		String verStr = stringArg(args, "dmnVersion");
		DmnVersion version = switch (verStr == null || verStr.isBlank() ? "1.6" : verStr) {
			case "1.6", "DMN_1_6" -> DmnVersion.DMN_1_6;
			case "1.5", "DMN_1_5" -> DmnVersion.DMN_1_5;
			case "1.3", "DMN_1_3" -> DmnVersion.DMN_1_3;
			default -> throw new IllegalArgumentException("Unsupported dmnVersion: " + verStr + " (use 1.6, 1.5, 1.3)");
		};
		DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrScalarProducer().produce(input.source(),
				input.resolver());
		var bundle = new DmnIrScalarDmnExporter().export(verified, version);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("dmnVersion", version.name());
		out.put("rootDocument", bundle.rootDocument());
		out.put("files", new ArrayList<>(bundle.documents().keySet()));

		String outDirStr = stringArg(args, "outDir");
		if (outDirStr != null && !outDirStr.isBlank()) {
			requireWriteEnabled("dmn_export_dmn_xml");
			Path targetDir = resolveSandboxedPath(outDirStr);
			Files.createDirectories(targetDir);
			for (var e : bundle.documents().entrySet()) {
				Path targetFile = targetDir.resolve(e.getKey()).toAbsolutePath().normalize();
				if (!targetFile.startsWith(targetDir)) {
					throw new SecurityException("Exported filename escapes output directory: " + e.getKey());
				}
				assertRealPathWithinWorkspace(targetFile, e.getKey());
				Files.writeString(targetFile, e.getValue(), StandardCharsets.UTF_8);
			}
			out.put("written", true);
			out.put("outDir", workspaceRoot.relativize(targetDir).toString().replace('\\', '/'));
		} else {
			out.put("written", false);
			out.put("documents", bundle.documents());
		}
		return out;
	}

	private Map<String, Object> runSynthesizeScenarios(Map<String, Object> args) throws IOException {
		LoadedInput input = loadInput(args);
		DmnSource source = input.source();
		if (looksLikeDmnXml(input.uri(), input.text())) {
			Definitions defs = new DmnXmlReader().read(input.text().getBytes(StandardCharsets.UTF_8));
			String dslText = DmnDslEmitter.emit(defs, DmnMcpServer::rewriteDmnExtToDecision);
			String dslUri = rewriteDmnExtToDecision(input.uri());
			source = new DmnSource(DmnSourceId.of(dslUri), dslText.getBytes(StandardCharsets.UTF_8));
		}
		DmnScenarioSynthesizer.SynthesisReport report = scenarioSynthesizer.synthesize(source, input.resolver());
		List<Map<String, Object>> scenarios = new ArrayList<>();
		for (var s : report.scenarios()) {
			Map<String, Object> sm = new LinkedHashMap<>();
			sm.put("name", s.name());
			sm.put("targetDecision", s.targetDecision());
			sm.put("ruleIndex", s.ruleIndex());
			sm.put("ruleOutputMatched", s.ruleOutputMatched());
			sm.put("dslTestBlock", s.dslTestBlock());
			scenarios.add(sm);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("modelName", report.modelName());
		out.put("totalRules", report.totalRules());
		out.put("reachableRules", report.reachableRules());
		out.put("scenarioCount", report.scenarios().size());
		out.put("scenarios", scenarios);
		out.put("renderedDslTests", report.renderedDslTests());
		return out;
	}

	private Map<String, Object> runConvertToDecision(Map<String, Object> args) throws IOException {
		String pathStr = stringArg(args, "path");
		String inlineSource = stringArg(args, "source");
		String outPathStr = stringArg(args, "outPath");
		DmnXmlReader xmlReader = new DmnXmlReader();

		String sourceFormat;
		Map<String, String> documents = new LinkedHashMap<>();
		String rootDsl;

		if (pathStr != null && !pathStr.isBlank() && pathStr.toLowerCase(Locale.ROOT).endsWith(".dmnir")) {
			Path file = resolveSandboxedPath(pathStr);
			if (!Files.isRegularFile(file)) {
				throw new IllegalArgumentException("File not found in workspace: " + pathStr);
			}
			if (Files.size(file) > MAX_INPUT_BYTES) {
				throw new IllegalArgumentException("Input file exceeds maximum allowed size: " + pathStr);
			}
			byte[] bytes = Files.readAllBytes(file);
			DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrArtifactReader().read(bytes);
			var bundle = new DmnIrScalarDmnExporter().export(verified, DmnVersion.DMN_1_6);
			sourceFormat = "dmnir";
			String firstDsl = null;
			for (var entry : bundle.documents().entrySet()) {
				Definitions defs = xmlReader.read(entry.getValue().getBytes(StandardCharsets.UTF_8));
				String dsl = DmnDslEmitter.emit(defs, DmnMcpServer::rewriteDmnExtToDecision);
				String outName = rewriteDmnExtToDecision(entry.getKey());
				documents.put(outName, dsl);
				if (entry.getKey().equals(bundle.rootDocument())) {
					firstDsl = dsl;
				}
			}
			rootDsl = firstDsl != null ? firstDsl : (documents.isEmpty() ? "" : documents.values().iterator().next());
		} else {
			LoadedInput input = loadInput(args);
			sourceFormat = "dmn-xml";
			if (!looksLikeDmnXml(input.uri(), input.text())) {
				rootDsl = dslReader.format(input.text());
				sourceFormat = "decision-dsl";
			} else {
				Definitions defs = xmlReader.read(input.text().getBytes(StandardCharsets.UTF_8));
				rootDsl = DmnDslEmitter.emit(defs, DmnMcpServer::rewriteDmnExtToDecision);
			}
			String name = pathStr != null && !pathStr.isBlank()
					? rewriteDmnExtToDecision(Path.of(pathStr).getFileName().toString())
					: "model.decision";
			documents.put(name, rootDsl);
		}

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("sourceFormat", sourceFormat);
		out.put("dsl", rootDsl);
		out.put("documents", documents);

		if (outPathStr != null && !outPathStr.isBlank()) {
			requireWriteEnabled(TOOL_CONVERT_TO_DECISION);
			Path target = resolveSandboxedPath(outPathStr);
			if (target.getParent() != null) {
				Files.createDirectories(target.getParent());
			}
			Files.writeString(target, rootDsl, StandardCharsets.UTF_8);
			out.put("written", true);
			out.put("outputPath", workspaceRoot.relativize(target).toString().replace('\\', '/'));
		} else {
			out.put("written", false);
		}
		return out;
	}

	private Map<String, Object> runListModels() throws IOException {
		List<Path> files = scanWorkspaceModelFiles();
		List<Map<String, Object>> models = new ArrayList<>(files.size());
		for (Path f : files) {
			String rel = workspaceRoot.relativize(f).toString().replace('\\', '/');
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("path", rel);
			m.put("uri", "dmn://workspace/" + rel);
			m.put("format", rel.toLowerCase(Locale.ROOT).endsWith(".decision") ? "decision" : "dmn-xml");
			models.add(m);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("count", models.size());
		out.put("models", models);
		return out;
	}

	private Map<String, Object> runWorkbench(Map<String, Object> args) throws IOException {
		Map<String, Object> listPayload = runListModels();
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> models = (List<Map<String, Object>>) listPayload.get("models");
		String requestedPath = stringArg(args, "path");
		String selectedPath = requestedPath;
		if ((selectedPath == null || selectedPath.isBlank()) && !models.isEmpty()) {
			selectedPath = (String) models.getFirst().get("path");
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("selectedPath", selectedPath == null ? "" : selectedPath);
		out.put("models", models);
		if (selectedPath != null && !selectedPath.isBlank()) {
			try {
				out.put("drg", runDrgGraph(Map.of("path", selectedPath)));
			} catch (Exception e) {
				out.put("drg", Map.of("ok", false, "error",
						e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
			}
		}
		return out;
	}

	private static boolean looksLikeDmnXml(String uri, String text) {
		if (text != null && text.stripLeading().startsWith("<")) {
			return true;
		}
		if (uri == null) {
			return false;
		}
		String lower = uri.toLowerCase(Locale.ROOT);
		return lower.endsWith(".dmn") || lower.endsWith(".xml");
	}

	private static String rewriteDmnExtToDecision(String pathOrName) {
		if (pathOrName == null) {
			return "";
		}
		String lower = pathOrName.toLowerCase(Locale.ROOT);
		if (lower.endsWith(".dmn")) {
			return pathOrName.substring(0, pathOrName.length() - ".dmn".length()) + ".decision";
		}
		if (lower.endsWith(".xml")) {
			return pathOrName.substring(0, pathOrName.length() - ".xml".length()) + ".decision";
		}
		return pathOrName;
	}

	private record LoadedInput(String uri, String text, DmnSource source, DmnModelResolver resolver) {
	}

	private LoadedInput loadInput(Map<String, Object> args) throws IOException {
		String pathStr = stringArg(args, "path");
		String inlineSource = stringArg(args, "source");
		if (pathStr != null && !pathStr.isBlank()) {
			Path file = resolveSandboxedPath(pathStr);
			if (!Files.isRegularFile(file)) {
				throw new IllegalArgumentException("File not found in workspace: " + pathStr);
			}
			if (inlineSource == null && Files.size(file) > MAX_INPUT_BYTES) {
				throw new IllegalArgumentException(
						"Input file exceeds maximum allowed size (" + MAX_INPUT_BYTES + " bytes): " + pathStr);
			}
			String text = inlineSource != null ? inlineSource : Files.readString(file, StandardCharsets.UTF_8);
			if (text.getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_BYTES) {
				throw new IllegalArgumentException(
						"Input source exceeds maximum allowed size (" + MAX_INPUT_BYTES + " bytes)");
			}
			String uri = file.toUri().toString();
			DmnSource src = new DmnSource(DmnSourceId.of(uri), text.getBytes(StandardCharsets.UTF_8));
			return new LoadedInput(uri, text, src, new FilesystemDmnModelResolver(workspaceRoot));
		}
		if (inlineSource != null) {
			if (inlineSource.getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_BYTES) {
				throw new IllegalArgumentException(
						"Input source exceeds maximum allowed size (" + MAX_INPUT_BYTES + " bytes)");
			}
			String uri = workspaceRoot.resolve("inline.decision").toUri().toString();
			DmnSource src = new DmnSource(DmnSourceId.of(uri), inlineSource.getBytes(StandardCharsets.UTF_8));
			return new LoadedInput(uri, inlineSource, src, new FilesystemDmnModelResolver(workspaceRoot));
		}
		throw new IllegalArgumentException(
				"Either 'path' (workspace-relative) or 'source' (inline DSL/XML) is required");
	}

	Path resolveSandboxedPath(String rawPath) {
		Path candidate = Path.of(rawPath);
		Path resolved = candidate.isAbsolute()
				? candidate.toAbsolutePath().normalize()
				: workspaceRoot.resolve(candidate).toAbsolutePath().normalize();
		if (!resolved.startsWith(workspaceRoot)) {
			throw new SecurityException("Path escapes workspace root sandbox: " + rawPath);
		}
		assertRealPathWithinWorkspace(resolved, rawPath);
		return resolved;
	}

	private void assertRealPathWithinWorkspace(Path resolved, String rawPath) {
		Path probe = resolved;
		while (probe != null && !Files.exists(probe)) {
			probe = probe.getParent();
		}
		if (probe != null) {
			try {
				Path realProbe = probe.toRealPath();
				if (!realProbe.startsWith(workspaceRoot)) {
					throw new SecurityException("Path escapes workspace root sandbox via symlink: " + rawPath);
				}
			} catch (IOException e) {
				throw new SecurityException("Unable to verify canonical path for: " + rawPath);
			}
		}
	}

	private List<Path> scanWorkspaceModelFiles() throws IOException {
		if (!Files.isDirectory(workspaceRoot)) {
			return List.of();
		}
		List<Path> found = new ArrayList<>();
		Files.walkFileTree(workspaceRoot, EnumSet.noneOf(FileVisitOption.class), MAX_RESOURCE_DEPTH,
				new SimpleFileVisitor<>() {
					@Override
					public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
						if (!dir.equals(workspaceRoot)) {
							Path fileName = dir.getFileName();
							if (fileName != null && IGNORED_DIRS.contains(fileName.toString())) {
								return FileVisitResult.SKIP_SUBTREE;
							}
						}
						return FileVisitResult.CONTINUE;
					}

					@Override
					public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
						if (found.size() >= MAX_RESOURCE_ENTRIES) {
							return FileVisitResult.TERMINATE;
						}
						if (!attrs.isRegularFile()) {
							return FileVisitResult.CONTINUE;
						}
						String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
						if (name.endsWith(".decision") || name.endsWith(".dmn")) {
							try {
								Path real = file.toRealPath();
								if (real.startsWith(workspaceRoot)) {
									found.add(file);
								}
							} catch (IOException ignored) {
								// Skip unreadable symlinks or transient files.
							}
						}
						return FileVisitResult.CONTINUE;
					}

					@Override
					public FileVisitResult visitFileFailed(Path file, IOException exc) {
						return FileVisitResult.CONTINUE;
					}
				});
		found.sort(Comparator.naturalOrder());
		return found;
	}

	private List<Map<String, Object>> listWorkspaceResources() throws IOException {
		List<Map<String, Object>> resources = new ArrayList<>();
		Map<String, Object> workbenchRes = new LinkedHashMap<>();
		workbenchRes.put("uri", WORKBENCH_UI_URI);
		workbenchRes.put("name", "DMN Workbench UI");
		workbenchRes.put("mimeType", MCP_APP_MIME_TYPE);
		workbenchRes.put("_meta", Map.of("ui", Map.of("prefersBorder", false)));
		resources.add(workbenchRes);

		for (Path f : scanWorkspaceModelFiles()) {
			String rel = workspaceRoot.relativize(f).toString().replace('\\', '/');
			Map<String, Object> res = new LinkedHashMap<>();
			res.put("uri", "dmn://workspace/" + rel);
			res.put("name", rel);
			res.put("mimeType", rel.endsWith(".decision") ? "text/x-dmn-decision" : "application/xml");
			resources.add(res);
		}
		return resources;
	}

	private String loadWorkbenchHtml() throws IOException {
		String overridePath = System.getenv("DMN_MCP_APP_HTML");
		if (overridePath != null && !overridePath.isBlank()) {
			Path p = Path.of(overridePath);
			if (Files.isRegularFile(p)) {
				return Files.readString(p, StandardCharsets.UTF_8);
			}
		}
		try (InputStream is = DmnMcpServer.class.getResourceAsStream(WORKBENCH_RESOURCE_PATH)) {
			if (is == null) {
				throw new IOException("Embedded DMN Workbench HTML resource not found: " + WORKBENCH_RESOURCE_PATH);
			}
			return new String(is.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	private Map<String, Object> runProveTableHealth(Map<String, Object> args) throws IOException {
		LoadedInput input = loadInput(args);
		String decision = stringArg(args, "decision");
		DmnCompilationResult comp = compiler.compile(input.source(), input.resolver(), DmnCompilerOptions.optimized());
		if (!comp.isSuccess()) {
			return Map.of("ok", false, "error", "Model failed to compile: " + comp.diagnostics());
		}
		DmnCompiledModel compiled = comp.compiledModel().orElseThrow();
		for (DmnTableHealthVerifierProvider provider : java.util.ServiceLoader
				.load(DmnTableHealthVerifierProvider.class)) {
			return provider.proveTableHealth(compiled, decision);
		}
		return Map.of("ok", false, "available", false, "error",
				"No formal table-health verifier provider on classpath. Add io.finmsg.dmn:dmn-verifier-ortools to enable CP-SAT proofs.");
	}

	private Map<String, Object> runCalibrateThresholds(Map<String, Object> args) {
		for (DmnThresholdCalibratorProvider provider : java.util.ServiceLoader
				.load(DmnThresholdCalibratorProvider.class)) {
			return provider.calibrate(args);
		}
		return Map.of("ok", false, "available", false, "error",
				"No threshold calibrator provider on classpath. Add io.finmsg.dmn:dmn-verifier-ortools to enable dynamic CP-SAT calibration.");
	}

	private Map<String, Object> runPreviewTarget(Map<String, Object> args) throws IOException {
		LoadedInput input = loadInput(args);
		String target = stringArg(args, "target");
		String mode = stringArg(args, "mode");
		String inputTable = stringArg(args, "inputTable");
		DmnCompilationResult comp = compiler.compile(input.source(), input.resolver(), DmnCompilerOptions.optimized());
		if (!comp.isSuccess()) {
			return Map.of("ok", false, "error", "Model failed to compile: " + comp.diagnostics());
		}
		return DmnTargetPreviewHelper.preview(comp.compiledModel().orElseThrow(), target, mode, inputTable);
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> runCounterfactual(Map<String, Object> args) throws IOException {
		LoadedInput input = loadInput(args);
		String decision = stringArg(args, "decision");
		if (decision == null || decision.isBlank()) {
			throw new IllegalArgumentException("dmn_counterfactual requires 'decision'");
		}
		if (!args.containsKey("desiredOutput")) {
			throw new IllegalArgumentException("dmn_counterfactual requires 'desiredOutput'");
		}
		Object desired = DmnValueCodec.decode(args.get("desiredOutput"), "desiredOutput");
		Map<String, Object> baseInputs = new LinkedHashMap<>();
		if (args.get("inputs") instanceof Map<?, ?> rawInputs) {
			for (var e : rawInputs.entrySet()) {
				String key = String.valueOf(e.getKey());
				baseInputs.put(key, DmnValueCodec.decode(e.getValue(), "inputs." + key));
			}
		}
		Set<String> immutable = new LinkedHashSet<>();
		if (args.get("immutable") instanceof List<?> rawImm) {
			for (Object o : rawImm) {
				if (o != null) {
					immutable.add(String.valueOf(o));
				}
			}
		}
		int budget = DmnCounterfactualSearcher.DEFAULT_BUDGET;
		if (args.get("budget") instanceof Number n) {
			budget = n.intValue();
		}
		String solver = stringArg(args, "solver");
		if (solver == null || solver.isBlank()) {
			boolean hasCpSat = java.util.ServiceLoader
					.load(io.finmsg.dmn.compiler.fixture.DmnCounterfactualSolverProvider.class).findFirst().isPresent();
			solver = hasCpSat ? "cp-sat" : "heuristic";
		}
		DmnCounterfactualSearcher.CounterfactualResult res = DmnCounterfactualSearcher.search(input.source(),
				input.resolver(), baseInputs, decision, desired, immutable, budget, solver);
		boolean ok = res.status() == DmnCounterfactualSearcher.Status.COUNTERFACTUAL_FOUND
				|| res.status() == DmnCounterfactualSearcher.Status.ALREADY_SATISFIED;
		List<Map<String, Object>> changes = new ArrayList<>();
		for (var ch : res.changedFields()) {
			Map<String, Object> cm = new LinkedHashMap<>();
			cm.put("field", ch.field());
			cm.put("from", DmnValueCodec.toExactJsonObject(ch.fromValue()));
			cm.put("to", DmnValueCodec.toExactJsonObject(ch.toValue()));
			changes.add(cm);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", ok);
		out.put("status", res.status().name());
		out.put("solverStatus", res.solverStatus().name());
		out.put("solver", solver);
		out.put("targetDecision", res.targetDecision());
		out.put("baselineOutput", DmnValueCodec.toExactJsonObject(res.baselineOutput()));
		out.put("desiredOutput", DmnValueCodec.toExactJsonObject(res.desiredOutput()));
		out.put("changedFields", changes);
		out.put("counterfactualInputs",
				res.counterfactualInputs() == null
						? null
						: DmnValueCodec.toExactJsonObject(res.counterfactualInputs()));
		out.put("evaluatedCandidates", res.evaluatedCandidates());
		out.put("explanation", res.explanation());
		return out;
	}

	private Map<String, Object> runImportKql(Map<String, Object> args) throws IOException {
		String kql = stringArg(args, "kql");
		String pathStr = stringArg(args, "path");
		String modelName = stringArg(args, "modelName");
		String outPathStr = stringArg(args, "outPath");
		if ((kql == null || kql.isBlank()) && pathStr != null && !pathStr.isBlank()) {
			Path file = resolveSandboxedPath(pathStr);
			if (!Files.isRegularFile(file)) {
				throw new IllegalArgumentException("KQL file not found in workspace: " + pathStr);
			}
			kql = Files.readString(file, StandardCharsets.UTF_8);
			if (modelName == null || modelName.isBlank()) {
				String fn = file.getFileName().toString();
				int dot = fn.lastIndexOf('.');
				modelName = dot > 0 ? fn.substring(0, dot) : fn;
			}
		}
		if (kql == null || kql.isBlank()) {
			throw new IllegalArgumentException("dmn_import_kql requires 'kql' (inline KQL text) or 'path'");
		}
		DmnKqlImporter.ImportResult res = DmnKqlImporter.importKql(kql, modelName);
		List<Map<String, Object>> diags = new ArrayList<>();
		for (var d : res.diagnostics()) {
			Map<String, Object> dm = new LinkedHashMap<>();
			dm.put("severity", d.severity());
			dm.put("code", d.code());
			dm.put("line", d.line());
			dm.put("message", d.message());
			diags.add(dm);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", res.ok());
		out.put("modelName", res.modelName());
		out.put("inputs", res.inputs());
		out.put("decisions", res.decisions());
		out.put("upstreamFeaturePrepKql", res.upstreamFeaturePrepKql());
		out.put("diagnostics", diags);
		out.put("dsl", res.dsl());
		if (res.ok() && outPathStr != null && !outPathStr.isBlank()) {
			requireWriteEnabled(TOOL_IMPORT_KQL);
			Path target = resolveSandboxedPath(outPathStr);
			if (target.getParent() != null) {
				Files.createDirectories(target.getParent());
			}
			Files.writeString(target, res.dsl(), StandardCharsets.UTF_8);
			out.put("written", true);
			out.put("outputPath", workspaceRoot.relativize(target).toString().replace('\\', '/'));
		} else {
			out.put("written", false);
		}
		return out;
	}

	private void handleResourcesRead(Object id, Map<String, Object> params) throws IOException {
		String uri = params == null ? null : stringArg(params, "uri");
		if (WORKBENCH_UI_URI.equals(uri)) {
			Map<String, Object> entry = new LinkedHashMap<>();
			entry.put("uri", WORKBENCH_UI_URI);
			entry.put("mimeType", MCP_APP_MIME_TYPE);
			entry.put("text", loadWorkbenchHtml());
			entry.put("_meta", Map.of("ui", Map.of("prefersBorder", false)));
			sendResult(id, Map.of("contents", List.of(entry)));
			return;
		}
		if (uri == null || !uri.startsWith("dmn://workspace/")) {
			sendError(id, -32602,
					"Unsupported or missing resource URI (expected ui://dmn/workbench.html or dmn://workspace/<relpath>)");
			return;
		}
		String rel = uri.substring("dmn://workspace/".length());
		try {
			Path file = resolveSandboxedPath(rel);
			if (!Files.isRegularFile(file)) {
				sendError(id, -32602, "Resource not found: " + uri);
				return;
			}
			if (Files.size(file) > MAX_INPUT_BYTES) {
				sendError(id, -32602, "Resource exceeds maximum size limit: " + uri);
				return;
			}
			String text = Files.readString(file, StandardCharsets.UTF_8);
			Map<String, Object> entry = new LinkedHashMap<>();
			entry.put("uri", uri);
			entry.put("mimeType", rel.endsWith(".decision") ? "text/x-dmn-decision" : "application/xml");
			entry.put("text", text);
			sendResult(id, Map.of("contents", List.of(entry)));
		} catch (SecurityException se) {
			sendError(id, -32602, se.getMessage());
		}
	}

	private static List<Map<String, Object>> buildPromptSchemas() {
		Map<String, Object> author = new LinkedHashMap<>();
		author.put("name", "author_decision_model");
		author.put("description",
				"Guide for authoring a valid .decision model with types, inputs, BKMs, decision tables, and inline tests.");
		author.put("arguments", List
				.of(Map.of("name", "domain", "description", "Target domain or policy description", "required", false)));

		Map<String, Object> fix = new LinkedHashMap<>();
		fix.put("name", "fix_dmn_diagnostics");
		fix.put("description",
				"Structured workflow to diagnose and repair DMN/FEEL errors using dmn_check, dmn_test, and dmn_format.");
		fix.put("arguments", List
				.of(Map.of("name", "path", "description", "Workspace-relative path to the model", "required", true)));

		return List.of(author, fix);
	}

	private void handlePromptsGet(Object id, Map<String, Object> params) throws IOException {
		String name = params == null ? null : stringArg(params, "name");
		@SuppressWarnings("unchecked")
		Map<String, Object> args = params != null && params.get("arguments") instanceof Map<?, ?> m
				? (Map<String, Object>) m
				: Map.of();
		if ("author_decision_model".equals(name)) {
			String domain = stringArg(args, "domain");
			String promptText = """
					Author a concise `.decision` model%s using DMN Compiler Toolkit conventions:
					1. Start with `model <Name>` and `namespace "urn:..."`.
					2. Declare `type`, `input`, optional `bkm`, and `decision` blocks with explicit `requires`/`uses`.
					3. Use `table` with an explicit hit policy (`unique`, `first`, `priority`, `any`, `collect`, `collect sum|min|max|count`, `rule order`, `output order`).
					4. Add inline `test "..." { given ... expect ... }` blocks and verify with `dmn_check`, `dmn_test`, and `dmn_format`.
					"""
					.formatted(domain != null && !domain.isBlank() ? " for " + domain : "");
			sendResult(id, Map.of("description", "Author a .decision model", "messages",
					List.of(Map.of("role", "user", "content", Map.of("type", "text", "text", promptText)))));
		} else if ("fix_dmn_diagnostics".equals(name)) {
			String path = stringArg(args, "path");
			String promptText = "Run `dmn_check` on `" + (path == null ? "<model.decision>" : path)
					+ "`, inspect every diagnostic span and phase, fix root-cause declarations/FEEL expressions, then verify with `dmn_test` and `dmn_format`.";
			sendResult(id, Map.of("description", "Fix DMN diagnostics", "messages",
					List.of(Map.of("role", "user", "content", Map.of("type", "text", "text", promptText)))));
		} else {
			sendError(id, -32602, "Unknown prompt: " + name);
		}
	}

	private void requireWriteEnabled(String tool) {
		if (!allowWrite) {
			throw new SecurityException("File writes are disabled in read-only MCP mode for '" + tool
					+ "'. Restart server with --allow-write or omit output path for in-memory execution.");
		}
	}

	private static String stringArg(Map<String, Object> args, String key) {
		Object v = args.get(key);
		return v instanceof String s ? s : null;
	}

	private static Map<String, Object> buildInitializeResult(Map<String, Object> params) {
		String requested = params == null ? null : stringArg(params, "protocolVersion");
		String negotiated = (requested != null && SUPPORTED_PROTOCOL_VERSIONS.contains(requested))
				? requested
				: PROTOCOL_VERSION;
		Map<String, Object> capabilities = new LinkedHashMap<>();
		capabilities.put("tools", Map.of());
		capabilities.put("resources", Map.of());
		capabilities.put("prompts", Map.of());
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("protocolVersion", negotiated);
		result.put("capabilities", capabilities);
		result.put("serverInfo", Map.of("name", "dmn-mcp", "version", "1.7.0"));
		return result;
	}

	private static List<Map<String, Object>> buildToolSchemas() {
		Map<String, Object> dmnVersionProp = prop("string", "Target DMN XML version: 1.6 (default), 1.5, or 1.3");
		dmnVersionProp.put("enum", List.of("1.6", "1.5", "1.3"));
		return List.of(
				toolSchema(TOOL_CHECK,
						"Validate a .decision or .dmn model (syntax, cross-file imports, types, and embedded FEEL).",
						Map.of("path", prop("string", "Workspace-relative path to .decision or .dmn file"), "source",
								prop("string", "Optional inline .decision or .dmn source text")),
						true, true),
				toolSchema(TOOL_FORMAT, "Format a .decision model using the comment-preserving canonical formatter.",
						Map.of("path", prop("string", "Workspace-relative path to .decision file"), "source",
								prop("string", "Optional inline .decision source text")),
						true, true),
				toolSchema(TOOL_TEST, "Execute inline test blocks in a .decision model using DmnDslTestRunner.",
						Map.of("path", prop("string", "Workspace-relative path to .decision file"), "source",
								prop("string", "Optional inline .decision source text")),
						true, true),
				toolSchema(TOOL_EVALUATE,
						"Evaluate a .decision or .dmn model against ad-hoc JSON input values and return decision outputs (and optional execution trace).",
						Map.of("path", prop("string", "Workspace-relative path to .decision or .dmn file"), "source",
								prop("string", "Optional inline .decision or .dmn source text"), "inputs",
								prop("object", "JSON object mapping input names to values"), "decision",
								prop("string", "Optional single decision name to evaluate (defaults to all decisions)"),
								"trace",
								prop("boolean",
										"Optional: when true, include per-decision matched/selected rule IDs and evaluated dependencies")),
						true, true),
				toolSchema(TOOL_DIFF_POLICY,
						"Compare two DMN/.decision policy versions (baseline vs. candidate) over a bounded dataset using FEEL-aware equality, reporting output changes, errors, and trace-only differences separately.",
						Map.of("baselinePath", prop("string", "Workspace-relative path to baseline (v1) model"),
								"candidatePath", prop("string", "Workspace-relative path to candidate (v2) model"),
								"datasetPath",
								prop("string", "Optional workspace-relative path to JSON array of {id, inputs} cases"),
								"dataset", prop("array", "Optional inline JSON array of {id, inputs} cases")),
						true, true),
				toolSchema(TOOL_DRG_GRAPH,
						"Return the read-only Decision Requirements Graph (JSON nodes/edges + Mermaid flowchart) for a .decision or .dmn model.",
						Map.of("path", prop("string", "Workspace-relative path to .decision or .dmn file"), "source",
								prop("string", "Optional inline .decision or .dmn source text")),
						true, true),
				toolSchema(TOOL_COMPILE_DMNIR,
						"Compile a model to portable DMNIR v1.0 and return its canonical SHA-256 digest (optional workspace-sandboxed outPath when --allow-write is enabled).",
						Map.of("path", prop("string", "Workspace-relative path to .decision or .dmn file"), "source",
								prop("string", "Optional inline source text"), "outPath",
								prop("string", "Optional workspace-relative output .dmnir file path")),
						false, true),
				toolSchema(TOOL_EXPORT_DMN_XML,
						"Export a model to standards-conforming DMN 1.6 / 1.5 / 1.3 XML (returns XML in-memory, or writes to workspace-sandboxed outDir when --allow-write is enabled).",
						Map.of("path", prop("string", "Workspace-relative path to .decision or .dmn file"), "source",
								prop("string", "Optional inline source text"), "dmnVersion", dmnVersionProp, "outDir",
								prop("string", "Optional workspace-relative output directory")),
						false, true),
				toolSchema(TOOL_SYNTHESIZE_SCENARIOS,
						"Synthesize minimal concrete input witnesses for decision-table rules and boundary conditions, verified via DmnRuntime, and emit runnable .decision test blocks.",
						Map.of("path", prop("string", "Workspace-relative path to .decision or .dmn file"), "source",
								prop("string", "Optional inline .decision or .dmn source text")),
						true, true),
				toolSchema(TOOL_CONVERT_TO_DECISION,
						"Convert a .dmn XML or .dmnir artifact into canonical .decision DSL source (returns DSL in-memory, or writes to workspace-sandboxed outPath when --allow-write is enabled).",
						Map.of("path", prop("string", "Workspace-relative path to .dmn, .xml, or .dmnir file"),
								"source", prop("string", "Optional inline DMN XML source text"), "outPath",
								prop("string", "Optional workspace-relative output .decision file path")),
						false, true),
				toolSchema(TOOL_LIST_MODELS,
						"List .decision and .dmn models in the workspace (skipping build/cache directories).", Map.of(),
						true, true),
				toolSchema(TOOL_PROVE_TABLE_HEALTH,
						"Formally prove decision-table completeness, overlap freedom, and dead/shadowed rules via OR-Tools CP-SAT, returning concrete counterexample witnesses and ready-to-insert .decision tests.",
						Map.of("path", prop("string", "Workspace-relative path to a .decision or .dmn model"), "source",
								prop("string", "Optional inline .decision or .dmn source text"), "decision",
								prop("string", "Optional decision name to verify (defaults to all tables)")),
						true, true),
				toolSchema(TOOL_CALIBRATE_THRESHOLDS,
						"Dynamically calibrate DMN fraud-detection numeric thresholds via OR-Tools CP-SAT over labeled transactions to minimize false positives under a hard recall constraint.",
						Map.of("samples",
								Map.of("type", "array", "description",
										"Labeled transactions: [{amount, velocity24h, riskScore, actualFraud}]"),
								"baseline",
								Map.of("type", "object", "description",
										"Optional baseline thresholds {amountThreshold, velocityThreshold, riskScoreThreshold}"),
								"falsePositiveWeight",
								prop("integer", "Objective weight per false positive (default 1)"),
								"falseNegativeWeight",
								prop("integer", "Objective weight per false negative (default 5)"),
								"maxAllowedFalseNegatives", prop("integer", "Hard cap on missed frauds (default 0)")),
						true, true),
				toolSchema(TOOL_PREVIEW_TARGET,
						"Compile and preview live Microsoft KQL, Apache Spark SQL, or Apache Flink SQL output + target preflight compatibility for a .decision or .dmn model.",
						Map.of("path", prop("string", "Workspace-relative path to a .decision or .dmn model"), "source",
								prop("string", "Optional inline .decision or .dmn source text"), "target",
								prop("string", "Target backend: kql (default), sparksql, or flinksql"), "mode",
								prop("string", "Optional target mode (KQL: tabular|function; Flink: cte|compact|ddl)"),
								"inputTable", prop("string", "Optional input table/stream name")),
						true, true),
				toolSchema(TOOL_COUNTERFACTUAL,
						"Find minimal, runtime-confirmed counterfactual input changes ('Why not this other outcome?') via OR-Tools CP-SAT (when available) or bounded heuristic search while respecting immutable fields.",
						Map.of("path", prop("string", "Workspace-relative path to a .decision or .dmn model"), "source",
								prop("string", "Optional inline .decision or .dmn source text"), "decision",
								prop("string", "Target decision name to explain"), "inputs",
								prop("object", "Baseline input map (JSON object)"), "desiredOutput",
								Map.of("description",
										"Desired target decision output (string, number, boolean, object, or null)"),
								"immutable",
								prop("array", "Optional list of input field names that must remain unchanged"),
								"solver",
								prop("string",
										"Solver backend: cp-sat (default when dmn-verifier-ortools is present) or heuristic"),
								"budget",
								prop("integer", "Optional maximum candidate evaluation budget (default 256)")),
						true, true),
				toolSchema(TOOL_IMPORT_KQL,
						"Lift stateless Microsoft KQL decision logic (case, iff, extend, where, in, between) into canonical .decision DSL while isolating stateful operators (summarize, join) into upstreamFeaturePrepKql.",
						Map.of("kql", prop("string", "Inline KQL query text to lift"), "path",
								prop("string", "Optional workspace-relative path to a .kql file"), "modelName",
								prop("string", "Optional target DMN model name"), "outPath",
								prop("string",
										"Optional workspace-relative .decision output path (requires --allow-write)")),
						false, true),
				workbenchToolSchema());
	}

	private static Map<String, Object> workbenchToolSchema() {
		Map<String, Object> tool = toolSchema(TOOL_WORKBENCH,
				"Open the interactive DMN Workbench MCP App (DRG graph viewer, live evaluator, diagnostics, inline tests, and .dmn-to-.decision converter).",
				Map.of("path", prop("string", "Optional workspace-relative path to a .decision or .dmn model")), true,
				true);
		tool.put("title", "DMN Workbench");
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("ui", Map.of("resourceUri", WORKBENCH_UI_URI));
		meta.put("com.google.antigravity/ui",
				Map.of("entrypoints", List.of(Map.of("type", "aux_pane", "title", "DMN Workbench"),
						Map.of("type", "global", "title", "DMN Workbench"))));
		tool.put("_meta", meta);
		return tool;
	}

	private static Map<String, Object> toolSchema(String name, String description, Map<String, Object> properties,
			boolean readOnly, boolean idempotent) {
		Map<String, Object> schema = new LinkedHashMap<>();
		schema.put("type", "object");
		schema.put("properties", properties);
		schema.put("additionalProperties", false);
		Map<String, Object> annotations = new LinkedHashMap<>();
		annotations.put("readOnlyHint", readOnly);
		annotations.put("destructiveHint", false);
		annotations.put("idempotentHint", idempotent);
		annotations.put("openWorldHint", false);
		Map<String, Object> tool = new LinkedHashMap<>();
		tool.put("name", name);
		tool.put("description", description);
		tool.put("inputSchema", schema);
		tool.put("annotations", annotations);
		return tool;
	}

	private static Map<String, Object> prop(String type, String description) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("type", type);
		m.put("description", description);
		return m;
	}

	private static Map<String, Object> toolSuccess(Map<String, Object> payload) {
		Map<String, Object> res = new LinkedHashMap<>();
		res.put("content", List.of(Map.of("type", "text", "text", JsonCodec.stringify(payload))));
		res.put("structuredContent", payload);
		res.put("isError", false);
		return res;
	}

	private static Map<String, Object> toolError(String code, String message) {
		Map<String, Object> errBody = new LinkedHashMap<>();
		errBody.put("ok", false);
		errBody.put("code", code);
		errBody.put("error", message);
		Map<String, Object> res = new LinkedHashMap<>();
		res.put("content", List.of(Map.of("type", "text", "text", JsonCodec.stringify(errBody))));
		res.put("structuredContent", errBody);
		res.put("isError", true);
		return res;
	}

	private void sendResult(Object id, Object result) throws IOException {
		Map<String, Object> resp = new LinkedHashMap<>();
		resp.put("jsonrpc", "2.0");
		resp.put("id", id);
		resp.put("result", result);
		writeLine(JsonCodec.stringify(resp));
	}

	private void sendError(Object id, int code, String message) throws IOException {
		Map<String, Object> err = new LinkedHashMap<>();
		err.put("code", code);
		err.put("message", message);
		Map<String, Object> resp = new LinkedHashMap<>();
		resp.put("jsonrpc", "2.0");
		resp.put("id", id);
		resp.put("error", err);
		writeLine(JsonCodec.stringify(resp));
	}

	private synchronized void writeLine(String json) throws IOException {
		out.write((json + "\n").getBytes(StandardCharsets.UTF_8));
		out.flush();
	}
}
