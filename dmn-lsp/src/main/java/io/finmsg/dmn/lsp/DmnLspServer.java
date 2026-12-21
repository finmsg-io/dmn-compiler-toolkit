package io.finmsg.dmn.lsp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-Java LSP 3.17 JSON-RPC 2.0 server communicating over standard
 * {@code Content-Length} framed streams ({@code stdin}/{@code stdout} in
 * production, or in-memory streams in tests).
 */
public final class DmnLspServer {

	public static final String CMD_RUN_TESTS = "dmn.runTests";
	public static final String CMD_COMPILE_DMNIR = "dmn.compileDmnIr";
	public static final String CMD_EXPORT_DMN_XML = "dmn.exportDmnXml";
	public static final String CMD_CONVERT_TO_DECISION = "dmn.convertToDecision";
	public static final String CMD_GET_DRG_GRAPH = "dmn.getDrgGraph";
	public static final String CMD_PROVE_TABLE_HEALTH = "dmn.proveTableHealth";

	private final InputStream in;
	private final OutputStream out;
	private final DmnLspWorkspace workspace;
	private final Set<Object> cancelledRequests = ConcurrentHashMap.newKeySet();
	private boolean shutdownRequested = false;

	public DmnLspServer(InputStream in, OutputStream out) {
		this(in, out, new DmnLspWorkspace());
	}

	public DmnLspServer(InputStream in, OutputStream out, DmnLspWorkspace workspace) {
		this.in = Objects.requireNonNull(in, "in");
		this.out = Objects.requireNonNull(out, "out");
		this.workspace = Objects.requireNonNull(workspace, "workspace");
	}

	public DmnLspWorkspace workspace() {
		return workspace;
	}

	/**
	 * Runs the JSON-RPC message loop until {@code exit} or EOF. Returns exit code
	 * {@code 0} after clean {@code shutdown} + {@code exit}, or {@code 1} if
	 * {@code exit} arrived without prior {@code shutdown}.
	 */
	public int run() throws IOException {
		BufferedInputStream bin = new BufferedInputStream(in);
		while (true) {
			String body = readMessage(bin);
			if (body == null) {
				return shutdownRequested ? 0 : 1;
			}
			Map<String, Object> msg;
			try {
				msg = JsonCodec.parseObject(body);
			} catch (Exception e) {
				sendError(null, -32700, "Parse error: " + e.getMessage());
				continue;
			}
			String method = (String) msg.get("method");
			Object id = msg.get("id");
			@SuppressWarnings("unchecked")
			Map<String, Object> params = (Map<String, Object>) msg.get("params");

			if ("exit".equals(method)) {
				return shutdownRequested ? 0 : 1;
			}
			if (method == null) {
				continue;
			}
			try {
				handleMessage(method, id, params);
			} catch (RuntimeException e) {
				System.err.println("dmn-lsp error handling " + method + ": " + e);
				e.printStackTrace(System.err);
				if (id != null) {
					sendError(id, -32603, "Internal error in " + method + ": "
							+ (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
				}
			}
		}
	}

	private void handleMessage(String method, Object id, Map<String, Object> params) throws IOException {
		switch (method) {
			case "initialize" -> {
				configureWorkspaceRoot(params);
				sendResult(id, buildInitializeResult());
			}
			case "initialized" -> {
				// No-op notification
			}
			case "shutdown" -> {
				shutdownRequested = true;
				sendResult(id, null);
			}
			case "$/cancelRequest" -> {
				if (params != null && params.get("id") != null) {
					cancelledRequests.add(params.get("id"));
				}
			}
			case "textDocument/didOpen" -> handleDidOpen(params);
			case "textDocument/didChange" -> handleDidChange(params);
			case "textDocument/didClose" -> handleDidClose(params);
			case "textDocument/formatting" -> handleFormatting(id, params);
			case "textDocument/completion" -> handleCompletion(id, params);
			case "textDocument/hover" -> handleHover(id, params);
			case "textDocument/definition" -> handleDefinition(id, params);
			case "textDocument/documentSymbol" -> handleDocumentSymbol(id, params);
			case "textDocument/codeLens" -> handleCodeLens(id, params);
			case "textDocument/signatureHelp" -> handleSignatureHelp(id, params);
			case "textDocument/references" -> handleReferences(id, params);
			case "textDocument/rename" -> handleRename(id, params);
			case "textDocument/codeAction" -> handleCodeAction(id, params);
			case "dmn/drgGraph" -> handleDrgGraph(id, params);
			case "dmn/evaluateDecision" -> handleEvaluateDecision(id, params);
			case "dmn/compareScenario" -> handleCompareScenario(id, params);
			case "dmn/inputSchema" -> handleInputSchema(id, params);
			case "dmn/stepBoundary" -> handleStepBoundary(id, params);
			case "dmn/targetPreflight" -> handleTargetPreflight(id, params);
			case "dmn/ruleCoverage" -> handleRuleCoverage(id, params);
			case "dmn/sanitizePayload" -> handleSanitizePayload(id, params);
			case "dmn/synthesizeTarget" -> handleSynthesizeTarget(id, params);
			case "dmn/explainOverlaps" -> handleExplainOverlaps(id, params);
			case "dmn/counterfactual" -> handleCounterfactual(id, params);
			case "dmn/traceReplay" -> handleTraceReplay(id, params);
			case "dmn/proveTableHealth" -> handleProveTableHealth(id, params);
			case "dmn/previewTarget" -> handlePreviewTarget(id, params);
			case "workspace/executeCommand" -> handleExecuteCommand(id, params);
			default -> {
				if (id != null) {
					sendError(id, -32601, "Method not found: " + method);
				}
			}
		}
	}

	@SuppressWarnings("unchecked")
	private void handleDidOpen(Map<String, Object> params) throws IOException {
		if (params == null) {
			return;
		}
		Map<String, Object> td = (Map<String, Object>) params.get("textDocument");
		if (td == null) {
			return;
		}
		String uri = (String) td.get("uri");
		int version = ((Number) td.getOrDefault("version", 0)).intValue();
		String text = (String) td.getOrDefault("text", "");
		workspace.open(uri, version, text);
		publishDiagnostics(uri, version);
	}

	@SuppressWarnings("unchecked")
	private void handleDidChange(Map<String, Object> params) throws IOException {
		if (params == null) {
			return;
		}
		Map<String, Object> td = (Map<String, Object>) params.get("textDocument");
		List<Object> changes = (List<Object>) params.get("contentChanges");
		if (td == null || changes == null || changes.isEmpty()) {
			return;
		}
		String uri = (String) td.get("uri");
		int version = ((Number) td.getOrDefault("version", 0)).intValue();
		Map<String, Object> lastChange = (Map<String, Object>) changes.getLast();
		String text = (String) lastChange.getOrDefault("text", "");
		workspace.change(uri, version, text);
		publishDiagnostics(uri, version);
		republishOtherOpenDocuments(uri);
	}

	@SuppressWarnings("unchecked")
	private void handleDidClose(Map<String, Object> params) throws IOException {
		if (params == null) {
			return;
		}
		Map<String, Object> td = (Map<String, Object>) params.get("textDocument");
		if (td == null) {
			return;
		}
		String uri = (String) td.get("uri");
		workspace.close(uri);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("uri", uri);
		payload.put("diagnostics", List.of());
		sendNotification("textDocument/publishDiagnostics", payload);
		republishOtherOpenDocuments(uri);
	}

	private void republishOtherOpenDocuments(String changedUri) throws IOException {
		for (var doc : workspace.openDocuments()) {
			if (!doc.uri().equals(changedUri)) {
				publishDiagnostics(doc.uri(), doc.version());
			}
		}
	}

	@SuppressWarnings("unchecked")
	private void configureWorkspaceRoot(Map<String, Object> params) {
		if (params == null) {
			return;
		}
		String rootUri = params.get("rootUri") instanceof String s ? s : null;
		if ((rootUri == null || rootUri.isBlank()) && params.get("workspaceFolders") instanceof List<?> folders
				&& !folders.isEmpty() && folders.getFirst() instanceof Map<?, ?> first) {
			Object u = first.get("uri");
			if (u instanceof String s) {
				rootUri = s;
			}
		}
		if (rootUri != null && !rootUri.isBlank()) {
			try {
				java.net.URI parsed = java.net.URI.create(rootUri);
				if ("file".equalsIgnoreCase(parsed.getScheme())) {
					workspace.setWorkspaceRoot(java.nio.file.Path.of(parsed));
				}
			} catch (Exception ignored) {
				// Ignore invalid rootUri
			}
		}
	}

	@SuppressWarnings("unchecked")
	private void handleDocumentSymbol(Object id, Map<String, Object> params) throws IOException {
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		Map<String, Object> td = params == null ? null : (Map<String, Object>) params.get("textDocument");
		String uri = td == null ? null : (String) td.get("uri");
		sendResult(id, uri == null ? List.of() : workspace.documentSymbols(uri, () -> isCancelled(id)));
	}

	@SuppressWarnings("unchecked")
	private void handleCodeLens(Object id, Map<String, Object> params) throws IOException {
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		Map<String, Object> td = params == null ? null : (Map<String, Object>) params.get("textDocument");
		String uri = td == null ? null : (String) td.get("uri");
		sendResult(id, uri == null ? List.of() : workspace.codeLenses(uri, () -> isCancelled(id)));
	}

	@SuppressWarnings("unchecked")
	private void handleFormatting(Object id, Map<String, Object> params) throws IOException {
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		Map<String, Object> td = params == null ? null : (Map<String, Object>) params.get("textDocument");
		String uri = td == null ? null : (String) td.get("uri");
		if (uri == null) {
			sendResult(id, List.of());
			return;
		}
		var edit = workspace.format(uri, () -> isCancelled(id));
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		sendResult(id, edit.map(List::of).orElse(List.of()));
	}

	@SuppressWarnings("unchecked")
	private void handleCompletion(Object id, Map<String, Object> params) throws IOException {
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		Map<String, Object> td = params == null ? null : (Map<String, Object>) params.get("textDocument");
		Map<String, Object> pos = params == null ? null : (Map<String, Object>) params.get("position");
		String uri = td == null ? null : (String) td.get("uri");
		if (uri == null || pos == null) {
			sendResult(id, List.of());
			return;
		}
		int line = ((Number) pos.getOrDefault("line", 0)).intValue();
		int character = ((Number) pos.getOrDefault("character", 0)).intValue();
		List<DmnLspWorkspace.CompletionItem> items = workspace.complete(uri, line, character, () -> isCancelled(id));
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		List<Map<String, Object>> jsonItems = new ArrayList<>(items.size());
		for (var item : items) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("label", item.label());
			m.put("kind", item.kind());
			m.put("detail", item.detail());
			jsonItems.add(m);
		}
		sendResult(id, jsonItems);
	}

	@SuppressWarnings("unchecked")
	private void handleHover(Object id, Map<String, Object> params) throws IOException {
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		Map<String, Object> td = params == null ? null : (Map<String, Object>) params.get("textDocument");
		Map<String, Object> pos = params == null ? null : (Map<String, Object>) params.get("position");
		String uri = td == null ? null : (String) td.get("uri");
		if (uri == null || pos == null) {
			sendResult(id, null);
			return;
		}
		int line = ((Number) pos.getOrDefault("line", 0)).intValue();
		int character = ((Number) pos.getOrDefault("character", 0)).intValue();
		var hover = workspace.hover(uri, line, character, () -> isCancelled(id));
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		if (hover.isEmpty()) {
			sendResult(id, null);
			return;
		}
		Map<String, Object> contents = new LinkedHashMap<>();
		contents.put("kind", "markdown");
		contents.put("value", hover.get().markdown());
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("contents", contents);
		result.put("range", DmnLspWorkspace.toRangeMap(hover.get().range()));
		sendResult(id, result);
	}

	@SuppressWarnings("unchecked")
	private void handleDefinition(Object id, Map<String, Object> params) throws IOException {
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		Map<String, Object> td = params == null ? null : (Map<String, Object>) params.get("textDocument");
		Map<String, Object> pos = params == null ? null : (Map<String, Object>) params.get("position");
		String uri = td == null ? null : (String) td.get("uri");
		if (uri == null || pos == null) {
			sendResult(id, null);
			return;
		}
		int line = ((Number) pos.getOrDefault("line", 0)).intValue();
		int character = ((Number) pos.getOrDefault("character", 0)).intValue();
		var loc = workspace.definition(uri, line, character, () -> isCancelled(id));
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		if (loc.isEmpty()) {
			sendResult(id, null);
			return;
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("uri", loc.get().uri());
		result.put("range", DmnLspWorkspace.toRangeMap(loc.get().range()));
		sendResult(id, result);
	}

	@SuppressWarnings("unchecked")
	private void handleDrgGraph(Object id, Map<String, Object> params) throws IOException {
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		Map<String, Object> td = params == null ? null : (Map<String, Object>) params.get("textDocument");
		String uri = td != null ? (String) td.get("uri") : (params == null ? null : (String) params.get("uri"));
		if (uri == null) {
			sendResult(id, null);
			return;
		}
		var graph = workspace.drgGraph(uri, () -> isCancelled(id));
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		sendResult(id, graph.map(DmnLspServer::toDrgGraphMap).orElse(null));
	}

	@SuppressWarnings("unchecked")
	private void handleEvaluateDecision(Object id, Map<String, Object> params) throws IOException {
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		Map<String, Object> td = params == null ? null : (Map<String, Object>) params.get("textDocument");
		String uri = td != null ? (String) td.get("uri") : (params == null ? null : (String) params.get("uri"));
		if (uri == null) {
			sendResult(id, Map.of("ok", false, "error", "Missing document URI"));
			return;
		}
		String decision = params != null && params.get("decision") instanceof String s ? s : null;
		Map<String, Object> inputs = params != null && params.get("inputs") instanceof Map<?, ?> m
				? (Map<String, Object>) m
				: Map.of();
		Map<String, Object> res = workspace.evaluateDecision(uri, decision, inputs, () -> isCancelled(id));
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		sendResult(id, res);
	}

	@SuppressWarnings("unchecked")
	private void handleCompareScenario(Object id, Map<String, Object> params) throws IOException {
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		Map<String, Object> td = params == null ? null : (Map<String, Object>) params.get("textDocument");
		String uri = td != null ? (String) td.get("uri") : (params == null ? null : (String) params.get("uri"));
		if (uri == null) {
			sendResult(id, Map.of("ok", false, "error", "Missing document URI"));
			return;
		}
		Map<String, Object> baseInputs = params != null && params.get("baselineInputs") instanceof Map<?, ?> m
				? (Map<String, Object>) m
				: Map.of();
		Map<String, Object> candInputs = params != null && params.get("candidateInputs") instanceof Map<?, ?> m
				? (Map<String, Object>) m
				: null;
		String baseSource = params != null && params.get("baselineSource") instanceof String s ? s : null;
		Map<String, Object> res = workspace.compareScenario(uri, baseInputs, candInputs, baseSource,
				() -> isCancelled(id));
		if (isCancelled(id)) {
			sendError(id, -32800, "Request cancelled");
			return;
		}
		sendResult(id, res);
	}

	@SuppressWarnings("unchecked")
	private static String extractUri(Map<String, Object> params) {
		if (params == null) {
			return null;
		}
		Map<String, Object> td = (Map<String, Object>) params.get("textDocument");
		return td != null ? (String) td.get("uri") : (String) params.get("uri");
	}

	private void handleInputSchema(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		String decision = params != null && params.get("decision") instanceof String s ? s : null;
		sendResult(id,
				uri == null
						? Map.of("ok", false, "error", "Missing document URI")
						: workspace.inputSchema(uri, decision, () -> isCancelled(id)));
	}

	@SuppressWarnings("unchecked")
	private void handleStepBoundary(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		if (uri == null) {
			sendResult(id, Map.of("ok", false, "error", "Missing document URI"));
			return;
		}
		Map<String, Object> baseInputs = params.get("baseInputs") instanceof Map<?, ?> m
				? (Map<String, Object>) m
				: Map.of();
		String fieldPath = String.valueOf(params.getOrDefault("fieldPath", ""));
		String start = String.valueOf(params.getOrDefault("start", "0"));
		String end = String.valueOf(params.getOrDefault("end", "0"));
		String step = String.valueOf(params.getOrDefault("step", "1"));
		String decision = params.get("decision") instanceof String s ? s : null;
		sendResult(id,
				workspace.stepBoundary(uri, baseInputs, fieldPath, start, end, step, decision, () -> isCancelled(id)));
	}

	private void handleTargetPreflight(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		String target = params != null && params.get("target") instanceof String s ? s : "java";
		sendResult(id,
				uri == null
						? Map.of("ok", false, "error", "Missing document URI")
						: workspace.targetPreflight(uri, target, () -> isCancelled(id)));
	}

	@SuppressWarnings("unchecked")
	private void handleRuleCoverage(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		if (uri == null) {
			sendResult(id, Map.of("ok", false, "error", "Missing document URI"));
			return;
		}
		List<Map<String, Object>> cases = params.get("cases") instanceof List<?> list
				? (List<Map<String, Object>>) list
				: List.of();
		sendResult(id, workspace.ruleCoverage(uri, cases, () -> isCancelled(id)));
	}

	private void handleSanitizePayload(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		String raw = params != null && params.get("payloadJson") instanceof String s ? s : "{}";
		String caseId = params != null && params.get("caseId") instanceof String s ? s : "sanitized-case-1";
		sendResult(id, workspace.sanitizePayload(uri, raw, caseId, () -> isCancelled(id)));
	}

	private void handleSynthesizeTarget(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		if (uri == null) {
			sendResult(id, Map.of("ok", false, "error", "Missing document URI"));
			return;
		}
		String decision = params.get("decision") instanceof String s ? s : null;
		Integer ruleIdx = params.get("ruleIndex") instanceof Number n ? n.intValue() : null;
		Object targetVal = params.get("targetOutput");
		sendResult(id, workspace.synthesizeTarget(uri, decision, ruleIdx, targetVal, () -> isCancelled(id)));
	}

	private void handleExplainOverlaps(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		sendResult(id,
				uri == null
						? Map.of("ok", false, "error", "Missing document URI")
						: workspace.explainOverlaps(uri, () -> isCancelled(id)));
	}

	private void handleProveTableHealth(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		String decision = params != null && params.get("decision") instanceof String s ? s : null;
		sendResult(id,
				uri == null
						? Map.of("ok", false, "error", "Missing document URI")
						: workspace.proveTableHealth(uri, decision, () -> isCancelled(id)));
	}

	@SuppressWarnings("unchecked")
	private void handleSignatureHelp(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		Map<String, Object> pos = params == null ? null : (Map<String, Object>) params.get("position");
		if (uri == null || pos == null) {
			sendResult(id, null);
			return;
		}
		int line = ((Number) pos.getOrDefault("line", 0)).intValue();
		int ch = ((Number) pos.getOrDefault("character", 0)).intValue();
		sendResult(id, workspace.signatureHelp(uri, line, ch, () -> isCancelled(id)));
	}

	@SuppressWarnings("unchecked")
	private void handleReferences(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		Map<String, Object> pos = params == null ? null : (Map<String, Object>) params.get("position");
		if (uri == null || pos == null) {
			sendResult(id, List.of());
			return;
		}
		int line = ((Number) pos.getOrDefault("line", 0)).intValue();
		int ch = ((Number) pos.getOrDefault("character", 0)).intValue();
		sendResult(id, workspace.references(uri, line, ch, () -> isCancelled(id)));
	}

	@SuppressWarnings("unchecked")
	private void handleRename(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		Map<String, Object> pos = params == null ? null : (Map<String, Object>) params.get("position");
		String newName = params != null && params.get("newName") instanceof String s ? s : null;
		if (uri == null || pos == null || newName == null) {
			sendResult(id, null);
			return;
		}
		int line = ((Number) pos.getOrDefault("line", 0)).intValue();
		int ch = ((Number) pos.getOrDefault("character", 0)).intValue();
		sendResult(id, workspace.rename(uri, line, ch, newName, () -> isCancelled(id)));
	}

	@SuppressWarnings("unchecked")
	private void handleCodeAction(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		Map<String, Object> ctx = params == null ? null : (Map<String, Object>) params.get("context");
		List<Map<String, Object>> diags = ctx != null && ctx.get("diagnostics") instanceof List<?> list
				? (List<Map<String, Object>>) list
				: List.of();
		sendResult(id, uri == null ? List.of() : workspace.codeActions(uri, diags, () -> isCancelled(id)));
	}

	@SuppressWarnings("unchecked")
	private void handleCounterfactual(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		if (uri == null) {
			sendResult(id, Map.of("ok", false, "error", "Missing document URI"));
			return;
		}
		Map<String, Object> inputs = params.get("inputs") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
		String decision = params.get("decision") instanceof String s ? s : null;
		Object targetOut = params.get("targetOutput");
		List<String> immutable = params.get("immutableFields") instanceof List<?> list
				? list.stream().map(String::valueOf).toList()
				: List.of();
		int budget = params.get("budget") instanceof Number n ? n.intValue() : 256;
		sendResult(id,
				workspace.counterfactual(uri, inputs, decision, targetOut, immutable, budget, () -> isCancelled(id)));
	}

	@SuppressWarnings("unchecked")
	private void handleTraceReplay(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		if (uri == null) {
			sendResult(id, Map.of("ok", false, "error", "Missing document URI"));
			return;
		}
		Map<String, Object> inputs = params.get("inputs") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
		sendResult(id, workspace.traceReplay(uri, inputs, () -> isCancelled(id)));
	}

	private void handlePreviewTarget(Object id, Map<String, Object> params) throws IOException {
		String uri = extractUri(params);
		if (uri == null) {
			sendResult(id, Map.of("ok", false, "error", "Missing document URI"));
			return;
		}
		String target = params != null && params.get("target") instanceof String s ? s : "kql";
		String mode = params != null && params.get("mode") instanceof String s ? s : null;
		String inputTable = params != null && params.get("inputTable") instanceof String s ? s : null;
		sendResult(id, workspace.previewTarget(uri, target, mode, inputTable, () -> isCancelled(id)));
	}

	@SuppressWarnings("unchecked")
	private void handleExecuteCommand(Object id, Map<String, Object> params) throws IOException {
		if (params == null) {
			sendError(id, -32602, "Missing params");
			return;
		}
		String command = (String) params.get("command");
		List<Object> arguments = (List<Object>) params.get("arguments");
		if (command == null || arguments == null || arguments.isEmpty()) {
			sendError(id, -32602, "Unsupported command or missing URI argument: " + command);
			return;
		}
		String uri = String.valueOf(arguments.getFirst());
		try {
			switch (command) {
				case CMD_RUN_TESTS -> {
					List<DmnLspWorkspace.TestCaseOutcome> outcomes = workspace.runTests(uri);
					List<Map<String, Object>> list = new ArrayList<>();
					for (var o : outcomes) {
						Map<String, Object> m = new LinkedHashMap<>();
						m.put("testName", o.testName());
						m.put("passed", o.passed());
						m.put("failures", o.failures());
						m.put("line", o.line0());
						list.add(m);
					}
					Map<String, Object> result = new LinkedHashMap<>();
					result.put("uri", uri);
					result.put("results", list);
					sendResult(id, result);
				}
				case CMD_COMPILE_DMNIR -> {
					String outPath = arguments.size() >= 2 && arguments.get(1) != null
							? String.valueOf(arguments.get(1))
							: null;
					var compiled = workspace.compileDmnIr(uri, outPath);
					Map<String, Object> result = new LinkedHashMap<>();
					result.put("uri", uri);
					result.put("outputPath", compiled.outputPath());
					result.put("bytes", compiled.bytes());
					result.put("sha256", compiled.sha256());
					sendResult(id, result);
				}
				case CMD_EXPORT_DMN_XML -> {
					String outDir = arguments.size() >= 2 && arguments.get(1) != null
							? String.valueOf(arguments.get(1))
							: null;
					String dmnVersion = arguments.size() >= 3 && arguments.get(2) != null
							? String.valueOf(arguments.get(2))
							: "1.6";
					var exported = workspace.exportDmnXml(uri, outDir, dmnVersion);
					Map<String, Object> result = new LinkedHashMap<>();
					result.put("uri", uri);
					result.put("dmnVersion", exported.dmnVersion());
					result.put("outDir", exported.outDir());
					result.put("rootDocument", exported.rootDocument());
					result.put("files", exported.files());
					sendResult(id, result);
				}
				case CMD_CONVERT_TO_DECISION -> {
					String outPath = arguments.size() >= 2 && arguments.get(1) != null
							? String.valueOf(arguments.get(1))
							: null;
					var converted = workspace.convertToDecision(uri, outPath);
					Map<String, Object> result = new LinkedHashMap<>();
					result.put("uri", uri);
					result.put("sourceKind", converted.sourceKind());
					result.put("outputPath", converted.outputPath());
					result.put("files", converted.files());
					sendResult(id, result);
				}
				case CMD_GET_DRG_GRAPH -> {
					var graph = workspace.drgGraph(uri, () -> isCancelled(id));
					sendResult(id, graph.map(DmnLspServer::toDrgGraphMap).orElse(null));
				}
				default -> sendError(id, -32602, "Unsupported command: " + command);
			}
		} catch (Exception e) {
			sendError(id, -32603, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
		}
	}

	private static Map<String, Object> toDrgGraphMap(DmnLspWorkspace.DrgGraph graph) {
		List<Map<String, Object>> nodes = new ArrayList<>(graph.nodes().size());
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
		List<Map<String, Object>> edges = new ArrayList<>(graph.edges().size());
		for (var e : graph.edges()) {
			Map<String, Object> em = new LinkedHashMap<>();
			em.put("from", e.from());
			em.put("to", e.to());
			em.put("kind", e.kind());
			edges.add(em);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("uri", graph.uri());
		out.put("modelName", graph.modelName());
		out.put("namespace", graph.namespace());
		out.put("stale", graph.stale());
		out.put("mermaid", graph.mermaid());
		out.put("nodes", nodes);
		out.put("edges", edges);
		return out;
	}

	private void publishDiagnostics(String uri, int version) throws IOException {
		var computed = workspace.computeDiagnostics(uri, version, () -> false);
		if (computed.isEmpty()) {
			return; // Stale version discarded
		}
		List<Map<String, Object>> diagList = new ArrayList<>();
		for (var d : computed.get()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("range", DmnLspWorkspace.toRangeMap(d.range()));
			m.put("severity", d.severity());
			m.put("code", d.code());
			m.put("source", d.source());
			m.put("message", d.message());
			diagList.add(m);
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("uri", uri);
		payload.put("version", version);
		payload.put("diagnostics", diagList);
		sendNotification("textDocument/publishDiagnostics", payload);
	}

	private boolean isCancelled(Object id) {
		return id != null && cancelledRequests.remove(id);
	}

	private static Map<String, Object> buildInitializeResult() {
		Map<String, Object> completionProvider = new LinkedHashMap<>();
		completionProvider.put("triggerCharacters", List.of("."));

		Map<String, Object> executeCommandProvider = new LinkedHashMap<>();
		executeCommandProvider.put("commands", List.of(CMD_RUN_TESTS, CMD_COMPILE_DMNIR, CMD_EXPORT_DMN_XML,
				CMD_CONVERT_TO_DECISION, CMD_GET_DRG_GRAPH));

		Map<String, Object> capabilities = new LinkedHashMap<>();
		capabilities.put("textDocumentSync", 1); // Full document sync
		capabilities.put("documentFormattingProvider", true);
		capabilities.put("hoverProvider", true);
		capabilities.put("definitionProvider", true);
		capabilities.put("documentSymbolProvider", true);
		capabilities.put("codeLensProvider", Map.of("resolveProvider", false));
		capabilities.put("signatureHelpProvider", Map.of("triggerCharacters", List.of("(", ",")));
		capabilities.put("referencesProvider", true);
		capabilities.put("renameProvider", true);
		capabilities.put("codeActionProvider", true);
		capabilities.put("completionProvider", completionProvider);
		capabilities.put("executeCommandProvider", executeCommandProvider);

		Map<String, Object> serverInfo = new LinkedHashMap<>();
		serverInfo.put("name", "dmn-lsp");
		serverInfo.put("version", "1.7.0");

		Map<String, Object> result = new LinkedHashMap<>();
		result.put("capabilities", capabilities);
		result.put("serverInfo", serverInfo);
		return result;
	}

	private void sendResult(Object id, Object result) throws IOException {
		Map<String, Object> response = new LinkedHashMap<>();
		response.put("jsonrpc", "2.0");
		response.put("id", id);
		response.put("result", result);
		writeMessage(JsonCodec.stringify(response));
	}

	private void sendError(Object id, int code, String message) throws IOException {
		Map<String, Object> err = new LinkedHashMap<>();
		err.put("code", code);
		err.put("message", message);
		Map<String, Object> response = new LinkedHashMap<>();
		response.put("jsonrpc", "2.0");
		response.put("id", id);
		response.put("error", err);
		writeMessage(JsonCodec.stringify(response));
	}

	private void sendNotification(String method, Object params) throws IOException {
		Map<String, Object> notif = new LinkedHashMap<>();
		notif.put("jsonrpc", "2.0");
		notif.put("method", method);
		notif.put("params", params);
		writeMessage(JsonCodec.stringify(notif));
	}

	private synchronized void writeMessage(String json) throws IOException {
		byte[] body = json.getBytes(StandardCharsets.UTF_8);
		String header = "Content-Length: " + body.length + "\r\n\r\n";
		out.write(header.getBytes(StandardCharsets.US_ASCII));
		out.write(body);
		out.flush();
	}

	static String readMessage(BufferedInputStream bin) throws IOException {
		int contentLength = -1;
		while (true) {
			String line = readHeaderLine(bin);
			if (line == null) {
				return null;
			}
			if (line.isEmpty()) {
				break;
			}
			int colon = line.indexOf(':');
			if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Content-Length")) {
				contentLength = Integer.parseInt(line.substring(colon + 1).trim());
			}
		}
		if (contentLength < 0) {
			throw new IOException("Missing Content-Length header");
		}
		byte[] buf = bin.readNBytes(contentLength);
		if (buf.length < contentLength) {
			return null;
		}
		return new String(buf, StandardCharsets.UTF_8);
	}

	private static String readHeaderLine(BufferedInputStream bin) throws IOException {
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		int prev = -1;
		while (true) {
			int b = bin.read();
			if (b == -1) {
				return baos.size() == 0 ? null : baos.toString(StandardCharsets.US_ASCII);
			}
			if (b == '\n') {
				byte[] arr = baos.toByteArray();
				int len = (prev == '\r' && arr.length > 0) ? arr.length - 1 : arr.length;
				return new String(arr, 0, len, StandardCharsets.US_ASCII);
			}
			baos.write(b);
			prev = b;
		}
	}
}
