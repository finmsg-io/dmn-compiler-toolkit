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
			Map<String, Object> msg = JsonCodec.parseObject(body);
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
			handleMessage(method, id, params);
		}
	}

	private void handleMessage(String method, Object id, Map<String, Object> params) throws IOException {
		switch (method) {
			case "initialize" -> sendResult(id, buildInitializeResult());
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
	private void handleExecuteCommand(Object id, Map<String, Object> params) throws IOException {
		if (params == null) {
			sendError(id, -32602, "Missing params");
			return;
		}
		String command = (String) params.get("command");
		List<Object> arguments = (List<Object>) params.get("arguments");
		if (!CMD_RUN_TESTS.equals(command) || arguments == null || arguments.isEmpty()) {
			sendError(id, -32602, "Unsupported command or missing URI argument: " + command);
			return;
		}
		String uri = String.valueOf(arguments.getFirst());
		try {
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
		} catch (Exception e) {
			sendError(id, -32603, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
		}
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
		executeCommandProvider.put("commands", List.of(CMD_RUN_TESTS));

		Map<String, Object> capabilities = new LinkedHashMap<>();
		capabilities.put("textDocumentSync", 1); // Full document sync
		capabilities.put("documentFormattingProvider", true);
		capabilities.put("completionProvider", completionProvider);
		capabilities.put("executeCommandProvider", executeCommandProvider);

		Map<String, Object> serverInfo = new LinkedHashMap<>();
		serverInfo.put("name", "dmn-lsp");
		serverInfo.put("version", "1.3.0-dev");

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
