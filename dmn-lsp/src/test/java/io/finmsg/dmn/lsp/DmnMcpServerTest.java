package io.finmsg.dmn.lsp;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DmnMcpServerTest {

	private static List<Map<String, Object>> runSession(Path workspaceRoot, boolean allowWrite,
			List<Map<String, Object>> requests) throws IOException {
		StringBuilder inBuf = new StringBuilder();
		for (var req : requests) {
			inBuf.append(JsonCodec.stringify(req)).append('\n');
		}
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		DmnMcpServer server = new DmnMcpServer(
				new ByteArrayInputStream(inBuf.toString().getBytes(StandardCharsets.UTF_8)), outBuf, workspaceRoot,
				allowWrite);
		assertEquals(0, server.run());

		List<Map<String, Object>> responses = new ArrayList<>();
		for (String line : outBuf.toString(StandardCharsets.UTF_8).split("\n")) {
			String trimmed = line.trim();
			if (!trimmed.isEmpty()) {
				responses.add(JsonCodec.parseObject(trimmed));
			}
		}
		return responses;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> parseToolPayload(Map<String, Object> response) {
		Map<String, Object> result = (Map<String, Object>) response.get("result");
		List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
		return JsonCodec.parseObject((String) content.getFirst().get("text"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void endToEndMcpSessionSupportsAllSixToolsAndEnforcesReadOnlyAndPathSandbox(@TempDir Path workspace)
			throws Exception {
		Path modelFile = workspace.resolve("fee.decision");
		Files.writeString(modelFile, """
				// Fee policy
				model Fee
				namespace "urn:mcp:fee"

				input Amount: number
				decision Fee: number
				  requires Amount
				  = Amount * 0.01

				test "basic fee" {
				  given Amount = 1000
				  expect Fee = 10
				}
				""", StandardCharsets.UTF_8);

		List<Map<String, Object>> requests = List.of(
				Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize", "params", Map.of()),
				Map.of("jsonrpc", "2.0", "method", "notifications/initialized", "params", Map.of()),
				Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/list", "params", Map.of()),
				Map.of("jsonrpc", "2.0", "id", 3, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_CHECK, "arguments", Map.of("path", "fee.decision"))),
				Map.of("jsonrpc", "2.0", "id", 4, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_FORMAT, "arguments", Map.of("path", "fee.decision"))),
				Map.of("jsonrpc", "2.0", "id", 5, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_TEST, "arguments", Map.of("path", "fee.decision"))),
				Map.of("jsonrpc", "2.0", "id", 6, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_DRG_GRAPH, "arguments", Map.of("path", "fee.decision"))),
				// In-memory compile succeeds in read-only mode
				Map.of("jsonrpc", "2.0", "id", 7, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_COMPILE_DMNIR, "arguments", Map.of("path", "fee.decision"))),
				// In-memory XML export succeeds in read-only mode
				Map.of("jsonrpc", "2.0", "id", 8, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_EXPORT_DMN_XML, "arguments", Map.of("path", "fee.decision"))),
				// Writing to disk MUST be rejected in read-only mode
				Map.of("jsonrpc", "2.0", "id", 9, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_COMPILE_DMNIR, "arguments",
								Map.of("path", "fee.decision", "outPath", "out/fee.dmnir"))),
				// Path traversal escaping workspace MUST be rejected
				Map.of("jsonrpc", "2.0", "id", 10, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_CHECK, "arguments", Map.of("path", "../escape.decision"))));

		List<Map<String, Object>> responses = runSession(workspace, false, requests);
		Map<Long, Map<String, Object>> byId = new LinkedHashMap<>();
		for (var r : responses) {
			byId.put(((Number) r.get("id")).longValue(), r);
		}

		// id=1: initialize
		Map<String, Object> initRes = (Map<String, Object>) byId.get(1L).get("result");
		assertEquals(DmnMcpServer.PROTOCOL_VERSION, initRes.get("protocolVersion"));

		// id=2: tools/list has all 7 tools
		List<Map<String, Object>> tools = (List<Map<String, Object>>) ((Map<String, Object>) byId.get(2L).get("result"))
				.get("tools");
		assertEquals(7, tools.size());

		// id=3: dmn_check ok
		assertEquals(Boolean.TRUE, parseToolPayload(byId.get(3L)).get("ok"));

		// id=4: dmn_format preserves comment
		assertTrue(((String) parseToolPayload(byId.get(4L)).get("formatted")).startsWith("// Fee policy\n"));

		// id=5: dmn_test 1/1 passed
		Map<String, Object> testPayload = parseToolPayload(byId.get(5L));
		assertEquals(Boolean.TRUE, testPayload.get("ok"));
		assertEquals(1L, testPayload.get("passed"));

		// id=6: dmn_drg_graph returns mermaid & nodes
		Map<String, Object> drgPayload = parseToolPayload(byId.get(6L));
		assertTrue(((String) drgPayload.get("mermaid")).startsWith("flowchart BT"));
		assertEquals(2, ((List<?>) drgPayload.get("nodes")).size());

		// id=7: in-memory compile returns canonical sha256 without writing
		Map<String, Object> compPayload = parseToolPayload(byId.get(7L));
		assertEquals(Boolean.FALSE, compPayload.get("written"));
		assertTrue(((String) compPayload.get("sha256")).startsWith("sha256:"));

		// id=8: in-memory export returns DMN 1.6 XML documents
		Map<String, Object> expPayload = parseToolPayload(byId.get(8L));
		assertEquals("DMN_1_6", expPayload.get("dmnVersion"));
		assertEquals(Boolean.FALSE, expPayload.get("written"));
		assertFalse(((Map<?, ?>) expPayload.get("documents")).isEmpty());

		// id=9: write denied in read-only mode
		assertEquals(Boolean.TRUE, ((Map<String, Object>) byId.get(9L).get("result")).get("isError"));
		assertEquals("SANDBOX_VIOLATION", parseToolPayload(byId.get(9L)).get("code"));
		assertFalse(Files.exists(workspace.resolve("out/fee.dmnir")));

		// id=10: path traversal rejected
		assertEquals(Boolean.TRUE, ((Map<String, Object>) byId.get(10L).get("result")).get("isError"));
		assertEquals("SANDBOX_VIOLATION", parseToolPayload(byId.get(10L)).get("code"));

		// Now verify --allow-write writes cleanly inside workspace
		List<Map<String, Object>> writeRes = runSession(workspace, true, List.of(
				Map.of("jsonrpc", "2.0", "id", 11, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_COMPILE_DMNIR, "arguments",
								Map.of("path", "fee.decision", "outPath", "out/fee.dmnir"))),
				Map.of("jsonrpc", "2.0", "id", 12, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_EXPORT_DMN_XML, "arguments",
								Map.of("path", "fee.decision", "outDir", "out/xml", "dmnVersion", "1.6")))));
		assertEquals(Boolean.TRUE, parseToolPayload(writeRes.get(0)).get("written"));
		assertTrue(Files.isRegularFile(workspace.resolve("out/fee.dmnir")));
		assertEquals(Boolean.TRUE, parseToolPayload(writeRes.get(1)).get("written"));
		assertTrue(Files.isDirectory(workspace.resolve("out/xml")));
	}

	@Test
	void patternCatalogSeedModelsPassCheckAndTestsViaMcp() throws Exception {
		Path catalogDir = Path.of("..", "examples", "pattern-catalog").toAbsolutePath().normalize();
		if (!Files.isDirectory(catalogDir)) {
			return;
		}
		List<Map<String, Object>> responses = runSession(catalogDir, false, List.of(
				Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_TEST, "arguments",
								Map.of("path", "tiered-fee-schedule.decision"))),
				Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_TEST, "arguments",
								Map.of("path", "date-window-eligibility.decision"))),
				Map.of("jsonrpc", "2.0", "id", 3, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_SYNTHESIZE_SCENARIOS, "arguments",
								Map.of("path", "tiered-fee-schedule.decision")))));

		Map<String, Object> feeTest = parseToolPayload(responses.get(0));
		assertEquals(Boolean.TRUE, feeTest.get("ok"), feeTest.toString());
		assertEquals(3L, feeTest.get("passed"));

		Map<String, Object> dateTest = parseToolPayload(responses.get(1));
		assertEquals(Boolean.TRUE, dateTest.get("ok"), dateTest.toString());
		assertEquals(2L, dateTest.get("passed"));

		Map<String, Object> synthRes = parseToolPayload(responses.get(2));
		assertEquals(Boolean.TRUE, synthRes.get("ok"), synthRes.toString());
		assertEquals(5L, synthRes.get("reachableRules"));
		assertTrue(((String) synthRes.get("renderedDslTests")).contains("test \"synth: FeeBps rule 1\""));
	}
}
