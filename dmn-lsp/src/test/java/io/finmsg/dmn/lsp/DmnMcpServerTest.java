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

		// id=2: tools/list has all 15 tools with annotations
		List<Map<String, Object>> tools = (List<Map<String, Object>>) ((Map<String, Object>) byId.get(2L).get("result"))
				.get("tools");
		assertEquals(15, tools.size());
		Map<String, Object> firstTool = tools.getFirst();
		Map<String, Object> annotations = (Map<String, Object>) firstTool.get("annotations");
		assertNotNull(annotations);
		assertEquals(Boolean.TRUE, annotations.get("readOnlyHint"));
		assertEquals(Boolean.FALSE, annotations.get("destructiveHint"));

		// id=3: dmn_check ok + structuredContent
		Map<String, Object> checkResult = (Map<String, Object>) byId.get(3L).get("result");
		assertNotNull(checkResult.get("structuredContent"));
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

	@Test
	@SuppressWarnings("unchecked")
	void evaluateResourcesPromptsProtocolNegotiationAndErrorHandling(@TempDir Path workspace) throws Exception {
		Path sharedDir = workspace.resolve("shared");
		Path appDir = workspace.resolve("app");
		Files.createDirectories(sharedDir);
		Files.createDirectories(appDir);

		Files.writeString(sharedDir.resolve("math.decision"), """
				model MathLib
				namespace "urn:mcp:math"

				bkm DoubleIt(x: number): number = x * 2
				""", StandardCharsets.UTF_8);

		Files.writeString(appDir.resolve("calc.decision"), """
				model Calc
				namespace "urn:mcp:calc"

				import Math from "../shared/math.decision" namespace "urn:mcp:math"

				input Value: number
				decision Doubled: number
				  requires Value
				  uses Math.DoubleIt#bkm_DoubleIt
				  = Math.DoubleIt(Value)
				""", StandardCharsets.UTF_8);

		List<Map<String, Object>> requests = List.of(
				// Legacy protocol version negotiation
				Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize", "params",
						Map.of("protocolVersion", "2024-11-05")),
				Map.of("jsonrpc", "2.0", "method", "notifications/cancelled", "params", Map.of("requestId", 999)),
				// Cross-directory import check inside workspaceRoot
				Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_CHECK, "arguments", Map.of("path", "app/calc.decision"))),
				// dmn_evaluate with ad-hoc inputs
				Map.of("jsonrpc", "2.0", "id", 3, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_EVALUATE, "arguments",
								Map.of("path", "app/calc.decision", "inputs", Map.of("Value", 21)))),
				// dmn_check syntax error returns structured diagnostics (not TOOL_ERROR)
				Map.of("jsonrpc", "2.0", "id", 4, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_CHECK, "arguments",
								Map.of("source", "model Broken\nnamespace \"urn:x\"\ndecision Bad = @@@"))),
				// resources/list and resources/read
				Map.of("jsonrpc", "2.0", "id", 5, "method", "resources/list", "params", Map.of()),
				Map.of("jsonrpc", "2.0", "id", 6, "method", "resources/read", "params",
						Map.of("uri", "dmn://workspace/app/calc.decision")),
				// prompts/list and prompts/get
				Map.of("jsonrpc", "2.0", "id", 7, "method", "prompts/list", "params", Map.of()),
				Map.of("jsonrpc", "2.0", "id", 8, "method", "prompts/get", "params",
						Map.of("name", "author_decision_model", "arguments", Map.of("domain", "payments"))),
				// Unknown tool returns JSON-RPC -32602
				Map.of("jsonrpc", "2.0", "id", 9, "method", "tools/call", "params",
						Map.of("name", "dmn_nonexistent", "arguments", Map.of())));

		List<Map<String, Object>> responses = runSession(workspace, false, requests);
		Map<Long, Map<String, Object>> byId = new LinkedHashMap<>();
		for (var r : responses) {
			byId.put(((Number) r.get("id")).longValue(), r);
		}

		assertEquals("2024-11-05", ((Map<String, Object>) byId.get(1L).get("result")).get("protocolVersion"));

		Map<String, Object> crossDirCheck = parseToolPayload(byId.get(2L));
		assertEquals(Boolean.TRUE, crossDirCheck.get("ok"), crossDirCheck.toString());

		Map<String, Object> evalPayload = parseToolPayload(byId.get(3L));
		assertEquals(Boolean.TRUE, evalPayload.get("ok"), evalPayload.toString());
		Map<String, Object> evalResults = (Map<String, Object>) evalPayload.get("results");
		assertEquals(42L, evalResults.get("Doubled"));

		Map<String, Object> brokenResult = (Map<String, Object>) byId.get(4L).get("result");
		assertEquals(Boolean.FALSE, brokenResult.get("isError"));
		Map<String, Object> brokenPayload = parseToolPayload(byId.get(4L));
		assertEquals(Boolean.FALSE, brokenPayload.get("ok"));
		List<Map<String, Object>> brokenDiags = (List<Map<String, Object>>) brokenPayload.get("diagnostics");
		assertFalse(brokenDiags.isEmpty());
		assertEquals("PARSE", brokenDiags.getFirst().get("phase"));

		List<Map<String, Object>> resources = (List<Map<String, Object>>) ((Map<String, Object>) byId.get(5L)
				.get("result")).get("resources");
		assertEquals(3, resources.size());
		assertEquals(DmnMcpServer.WORKBENCH_UI_URI, resources.getFirst().get("uri"));
		List<Map<String, Object>> readContents = (List<Map<String, Object>>) ((Map<String, Object>) byId.get(6L)
				.get("result")).get("contents");
		assertTrue(((String) readContents.getFirst().get("text")).contains("model Calc"));

		List<Map<String, Object>> prompts = (List<Map<String, Object>>) ((Map<String, Object>) byId.get(7L)
				.get("result")).get("prompts");
		assertEquals(2, prompts.size());
		Map<String, Object> promptRes = (Map<String, Object>) byId.get(8L).get("result");
		assertFalse(((List<?>) promptRes.get("messages")).isEmpty());

		Map<String, Object> unknownToolErr = (Map<String, Object>) byId.get(9L).get("error");
		assertNotNull(unknownToolErr);
		assertEquals(-32602L, unknownToolErr.get("code"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void mcpWorkbenchAppDmnXmlDrgAndConvertWork(@TempDir Path workspace) throws Exception {
		String dmnXml = """
				<?xml version="1.0" encoding="UTF-8"?>
				<definitions xmlns="https://www.omg.org/spec/DMN/20191111/MODEL/"
				             id="def_1" name="SimpleXml" namespace="urn:mcp:simple-xml">
				  <inputData id="in_x" name="X">
				    <variable id="var_x" name="X" typeRef="number"/>
				  </inputData>
				  <decision id="dec_y" name="DoubleX">
				    <variable id="var_y" name="DoubleX" typeRef="number"/>
				    <informationRequirement id="ir_1">
				      <requiredInput href="#in_x"/>
				    </informationRequirement>
				    <literalExpression id="le_1">
				      <text>X * 2</text>
				    </literalExpression>
				  </decision>
				</definitions>
				""";
		Files.writeString(workspace.resolve("simple.dmn"), dmnXml, StandardCharsets.UTF_8);
		// Ignored build directory should never appear in dmn_list_models or
		// resources/list
		Path targetDir = workspace.resolve("target");
		Files.createDirectories(targetDir);
		Files.writeString(targetDir.resolve("ignored.dmn"), dmnXml, StandardCharsets.UTF_8);

		List<Map<String, Object>> requests = List.of(
				Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list", "params", Map.of()),
				Map.of("jsonrpc", "2.0", "id", 2, "method", "resources/read", "params",
						Map.of("uri", DmnMcpServer.WORKBENCH_UI_URI)),
				Map.of("jsonrpc", "2.0", "id", 3, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_LIST_MODELS, "arguments", Map.of())),
				Map.of("jsonrpc", "2.0", "id", 4, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_DRG_GRAPH, "arguments", Map.of("path", "simple.dmn"))),
				Map.of("jsonrpc", "2.0", "id", 5, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_CONVERT_TO_DECISION, "arguments",
								Map.of("path", "simple.dmn"))),
				Map.of("jsonrpc", "2.0", "id", 6, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_WORKBENCH, "arguments", Map.of())));

		List<Map<String, Object>> responses = runSession(workspace, false, requests);
		Map<Long, Map<String, Object>> byId = new LinkedHashMap<>();
		for (var r : responses) {
			byId.put(((Number) r.get("id")).longValue(), r);
		}

		List<Map<String, Object>> tools = (List<Map<String, Object>>) ((Map<String, Object>) byId.get(1L).get("result"))
				.get("tools");
		Map<String, Object> wbTool = tools.stream().filter(t -> DmnMcpServer.TOOL_WORKBENCH.equals(t.get("name")))
				.findFirst().orElseThrow();
		Map<String, Object> wbMeta = (Map<String, Object>) wbTool.get("_meta");
		assertNotNull(wbMeta);
		assertEquals(DmnMcpServer.WORKBENCH_UI_URI, ((Map<String, Object>) wbMeta.get("ui")).get("resourceUri"));

		List<Map<String, Object>> uiContents = (List<Map<String, Object>>) ((Map<String, Object>) byId.get(2L)
				.get("result")).get("contents");
		assertEquals(DmnMcpServer.MCP_APP_MIME_TYPE, uiContents.getFirst().get("mimeType"));
		String uiHtml = (String) uiContents.getFirst().get("text");
		assertTrue(uiHtml.contains("DMN Workbench"), "expected workbench HTML");

		Map<String, Object> listPayload = parseToolPayload(byId.get(3L));
		assertEquals(1L, ((Number) listPayload.get("count")).longValue());

		Map<String, Object> drgPayload = parseToolPayload(byId.get(4L));
		assertEquals(Boolean.TRUE, drgPayload.get("ok"), drgPayload.toString());
		assertEquals(2, ((List<?>) drgPayload.get("nodes")).size());
		assertEquals(1, ((List<?>) drgPayload.get("edges")).size());

		Map<String, Object> convertPayload = parseToolPayload(byId.get(5L));
		assertEquals(Boolean.TRUE, convertPayload.get("ok"), convertPayload.toString());
		assertEquals("dmn-xml", convertPayload.get("sourceFormat"));
		assertTrue(((String) convertPayload.get("dsl")).contains("decision DoubleX"));

		Map<String, Object> wbPayload = parseToolPayload(byId.get(6L));
		assertEquals(Boolean.TRUE, wbPayload.get("ok"), wbPayload.toString());
		assertEquals("simple.dmn", wbPayload.get("selectedPath"));
		assertNotNull(wbPayload.get("drg"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void evaluateWithTraceAndDiffPolicyToolsWorkOverMcp(@TempDir Path workspace) throws Exception {
		String v1 = """
				model "Tier v1"
				namespace "urn:test:tier:v1"
				input Amount: number
				decision Tier: string
				  requires Amount
				  table FIRST {
				    when Amount: number => Tier: string
				    | >= 100 => "HIGH"
				    | >= 50  => "MEDIUM"
				    | -      => "LOW"
				  }
				""";
		String v2 = """
				model "Tier v2"
				namespace "urn:test:tier:v2"
				input Amount: number
				decision Tier: string
				  requires Amount
				  table FIRST {
				    when Amount: number => Tier: string
				    | >= 80 => "HIGH"
				    | >= 50 => "MEDIUM"
				    | < 10  => "LOW"
				    | -     => "LOW"
				  }
				""";
		Files.writeString(workspace.resolve("v1.decision"), v1);
		Files.writeString(workspace.resolve("v2.decision"), v2);

		List<Map<String, Object>> requests = List.of(
				Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_EVALUATE, "arguments",
								Map.of("path", "v1.decision", "inputs", Map.of("Amount", 120), "trace", true))),
				Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_DIFF_POLICY, "arguments",
								Map.of("baselinePath", "v1.decision", "candidatePath", "v2.decision", "dataset",
										List.of(Map.of("id", "small", "inputs", Map.of("Amount", 5)),
												Map.of("id", "mid", "inputs", Map.of("Amount", 90)),
												Map.of("id", "high", "inputs", Map.of("Amount", 150)))))));

		List<Map<String, Object>> responses = runSession(workspace, false, requests);
		Map<Long, Map<String, Object>> byId = new LinkedHashMap<>();
		for (var r : responses) {
			byId.put(((Number) r.get("id")).longValue(), r);
		}

		Map<String, Object> evalPayload = parseToolPayload(byId.get(1L));
		assertEquals(Boolean.TRUE, evalPayload.get("ok"));
		List<Map<String, Object>> trace = (List<Map<String, Object>>) evalPayload.get("trace");
		assertNotNull(trace);
		assertEquals(1, trace.size());
		assertEquals(List.of(0L, 1L, 2L), trace.getFirst().get("matchedRuleIds"));
		assertEquals(List.of(0L), trace.getFirst().get("selectedRuleIds"));

		Map<String, Object> diffPayload = parseToolPayload(byId.get(2L));
		assertEquals(Boolean.TRUE, diffPayload.get("ok"));
		assertEquals(3L, ((Number) diffPayload.get("totalCases")).longValue());
		assertEquals(1L, ((Number) diffPayload.get("outputChangedCases")).longValue());
		assertEquals(2L, ((Number) diffPayload.get("traceChangedOnlyCases")).longValue());
		assertEquals(0L, ((Number) diffPayload.get("unchangedCases")).longValue());
		assertEquals(0L, ((Number) diffPayload.get("errorCases")).longValue());
		List<Map<String, Object>> cases = (List<Map<String, Object>>) diffPayload.get("cases");
		List<Map<String, Object>> firstDeltas = (List<Map<String, Object>>) cases.getFirst().get("deltas");
		assertTrue(firstDeltas.getFirst().containsKey("baselineDependencies"));
		assertTrue(firstDeltas.getFirst().containsKey("candidateDependencies"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void diffPolicyOverMcpPreservesHighPrecisionDecimalsFromDatasetPath(@TempDir Path workspace) throws Exception {
		String v1 = """
				model "Precision v1"
				namespace "urn:test:precision:v1"
				input Rate: number
				decision Flag: string
				  requires Rate
				  = if Rate > 0.12345678901234567890123456788 then "ABOVE" else "BELOW"
				""";
		String v2 = """
				model "Precision v2"
				namespace "urn:test:precision:v2"
				input Rate: number
				decision Flag: string
				  requires Rate
				  = if Rate > 0.12345678901234567890123456789 then "ABOVE" else "BELOW"
				""";
		Files.writeString(workspace.resolve("prec-v1.decision"), v1);
		Files.writeString(workspace.resolve("prec-v2.decision"), v2);
		Files.writeString(workspace.resolve("prec-dataset.json"),
				"[{\"id\":\"threshold\",\"inputs\":{\"Rate\":0.12345678901234567890123456789}}]");

		List<Map<String, Object>> responses = runSession(workspace, false,
				List.of(Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_DIFF_POLICY, "arguments",
								Map.of("baselinePath", "prec-v1.decision", "candidatePath", "prec-v2.decision",
										"datasetPath", "prec-dataset.json")))));
		Map<String, Object> diffPayload = parseToolPayload(responses.getFirst());
		assertEquals(1L, ((Number) diffPayload.get("outputChangedCases")).longValue());
		List<Map<String, Object>> cases = (List<Map<String, Object>>) diffPayload.get("cases");
		List<Map<String, Object>> deltas = (List<Map<String, Object>>) cases.getFirst().get("deltas");
		assertEquals("ABOVE", deltas.getFirst().get("baselineValue"));
		assertEquals("BELOW", deltas.getFirst().get("candidateValue"));
	}
}
