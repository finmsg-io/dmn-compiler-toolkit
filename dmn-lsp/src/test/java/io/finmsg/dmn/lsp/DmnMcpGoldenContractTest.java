package io.finmsg.dmn.lsp;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Golden contract regression test locking all 15 MCP tool JSON schemas,
 * annotations, MCP App metadata, and JSON-RPC 2.0 stdio envelopes
 * ({@code GRAD-02}).
 */
class DmnMcpGoldenContractTest {

	private static final List<String> EXPECTED_TOOL_NAMES = List.of("dmn_check", "dmn_format", "dmn_test",
			"dmn_evaluate", "dmn_diff_policy", "dmn_drg_graph", "dmn_compile_dmnir", "dmn_export_dmn_xml",
			"dmn_synthesize_scenarios", "dmn_convert_to_decision", "dmn_list_models", "dmn_prove_table_health",
			"dmn_calibrate_thresholds", "dmn_preview_target", "dmn_counterfactual", "dmn_import_kql", "dmn_workbench");

	private static final Map<String, Set<String>> EXPECTED_SCHEMA_PROPS = Map.ofEntries(
			Map.entry("dmn_check", Set.of("path", "source")), Map.entry("dmn_format", Set.of("path", "source")),
			Map.entry("dmn_test", Set.of("path", "source")),
			Map.entry("dmn_evaluate", Set.of("path", "source", "inputs", "decision", "trace")),
			Map.entry("dmn_diff_policy", Set.of("baselinePath", "candidatePath", "datasetPath", "dataset")),
			Map.entry("dmn_drg_graph", Set.of("path", "source")),
			Map.entry("dmn_compile_dmnir", Set.of("path", "source", "outPath")),
			Map.entry("dmn_export_dmn_xml", Set.of("path", "source", "outDir", "dmnVersion")),
			Map.entry("dmn_synthesize_scenarios", Set.of("path", "source")),
			Map.entry("dmn_convert_to_decision", Set.of("path", "source", "outPath")),
			Map.entry("dmn_list_models", Set.of()),
			Map.entry("dmn_prove_table_health", Set.of("path", "source", "decision")),
			Map.entry("dmn_calibrate_thresholds",
					Set.of("samples", "baseline", "falsePositiveWeight", "falseNegativeWeight",
							"maxAllowedFalseNegatives")),
			Map.entry("dmn_preview_target", Set.of("path", "source", "target", "mode", "inputTable")),
			Map.entry("dmn_counterfactual",
					Set.of("path", "source", "decision", "inputs", "desiredOutput", "immutable", "solver", "budget")),
			Map.entry("dmn_import_kql", Set.of("kql", "path", "modelName", "outPath")),
			Map.entry("dmn_workbench", Set.of("path")));

	@Test
	@SuppressWarnings("unchecked")
	void locksAllFifteenToolSchemasAnnotationsAndStdioEnvelopes(@TempDir Path workspace) throws Exception {
		Files.writeString(workspace.resolve("policy.decision"), """
				model Policy
				namespace "urn:grad02:policy"

				input Amount: number
				decision Approved: boolean
				  requires Amount
				  = Amount <= 1000
				""", StandardCharsets.UTF_8);

		List<Map<String, Object>> reqs = List.of(
				Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize", "params",
						Map.of("protocolVersion", "2025-03-26")),
				Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/list", "params", Map.of()),
				Map.of("jsonrpc", "2.0", "id", 3, "method", "resources/list", "params", Map.of()),
				Map.of("jsonrpc", "2.0", "id", 4, "method", "resources/read", "params",
						Map.of("uri", DmnMcpServer.WORKBENCH_UI_URI)),
				Map.of("jsonrpc", "2.0", "id", 5, "method", "prompts/list", "params", Map.of()),
				Map.of("jsonrpc", "2.0", "id", 6, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_PREVIEW_TARGET, "arguments",
								Map.of("path", "policy.decision", "target", "kql"))),
				Map.of("jsonrpc", "2.0", "id", 7, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_COUNTERFACTUAL, "arguments",
								Map.of("path", "policy.decision", "decision", "Approved", "inputs",
										Map.of("Amount", 2500), "desiredOutput", true, "solver", "heuristic"))),
				Map.of("jsonrpc", "2.0", "id", 8, "method", "tools/call", "params",
						Map.of("name", DmnMcpServer.TOOL_CHECK, "arguments", Map.of("path", "../escape.decision"))));

		StringBuilder input = new StringBuilder();
		for (var r : reqs) {
			input.append(JsonCodec.stringify(r)).append('\n');
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		int rc = new DmnMcpServer(new ByteArrayInputStream(input.toString().getBytes(StandardCharsets.UTF_8)), out,
				workspace, false).run();
		assertEquals(0, rc);

		String[] lines = out.toString(StandardCharsets.UTF_8).trim().split("\n");
		assertEquals(reqs.size(), lines.length);

		// 1. initialize contract
		Map<String, Object> initRes = (Map<String, Object>) JsonCodec.parseObject(lines[0]).get("result");
		assertEquals("2025-03-26", initRes.get("protocolVersion"));
		Map<String, Object> serverInfo = (Map<String, Object>) initRes.get("serverInfo");
		assertEquals("dmn-mcp", serverInfo.get("name"));

		// 2. tools/list golden contract (exact names, schema properties, annotations)
		List<Map<String, Object>> tools = (List<Map<String, Object>>) ((Map<String, Object>) JsonCodec
				.parseObject(lines[1]).get("result")).get("tools");
		List<String> actualNames = tools.stream().map(t -> String.valueOf(t.get("name"))).toList();
		assertEquals(EXPECTED_TOOL_NAMES, actualNames, "MCP tool list drifted from golden contract");

		for (Map<String, Object> tool : tools) {
			String name = String.valueOf(tool.get("name"));
			Map<String, Object> schema = (Map<String, Object>) tool.get("inputSchema");
			assertEquals("object", schema.get("type"), "tool=" + name);
			assertEquals(Boolean.FALSE, schema.get("additionalProperties"), "tool=" + name);
			Map<String, Object> props = (Map<String, Object>) schema.get("properties");
			assertEquals(EXPECTED_SCHEMA_PROPS.get(name), props.keySet(), "Schema properties drifted for " + name);

			Map<String, Object> ann = (Map<String, Object>) tool.get("annotations");
			assertNotNull(ann, "Missing annotations on " + name);
			assertEquals(Boolean.FALSE, ann.get("destructiveHint"), "tool=" + name);
			assertEquals(Boolean.FALSE, ann.get("openWorldHint"), "tool=" + name);

			if ("dmn_workbench".equals(name)) {
				Map<String, Object> meta = (Map<String, Object>) tool.get("_meta");
				assertNotNull(meta);
				Map<String, Object> ui = (Map<String, Object>) meta.get("ui");
				assertEquals(DmnMcpServer.WORKBENCH_UI_URI, ui.get("resourceUri"));
			}
		}

		// 3. resources/list + resources/read ui://dmn/workbench.html
		List<Map<String, Object>> resources = (List<Map<String, Object>>) ((Map<String, Object>) JsonCodec
				.parseObject(lines[2]).get("result")).get("resources");
		assertEquals(DmnMcpServer.WORKBENCH_UI_URI, resources.getFirst().get("uri"));

		List<Map<String, Object>> uiContents = (List<Map<String, Object>>) ((Map<String, Object>) JsonCodec
				.parseObject(lines[3]).get("result")).get("contents");
		assertEquals(DmnMcpServer.MCP_APP_MIME_TYPE, uiContents.getFirst().get("mimeType"));
		String html = String.valueOf(uiContents.getFirst().get("text"));
		assertTrue(html.contains("DMN Workbench"));
		assertTrue(html.contains("panelPreview"));
		assertTrue(html.contains("panelImportKql"));
		assertTrue(html.contains("evalCounterfactualSection"));

		// 4. prompts/list
		List<Map<String, Object>> prompts = (List<Map<String, Object>>) ((Map<String, Object>) JsonCodec
				.parseObject(lines[4]).get("result")).get("prompts");
		assertEquals(2, prompts.size());

		// 5. tools/call structured envelope (dmn_preview_target)
		Map<String, Object> previewRes = (Map<String, Object>) JsonCodec.parseObject(lines[5]).get("result");
		assertEquals(Boolean.FALSE, previewRes.get("isError"));
		assertNotNull(previewRes.get("content"));
		Map<String, Object> previewBody = (Map<String, Object>) previewRes.get("structuredContent");
		assertEquals("kql", previewBody.get("target"));
		assertNotNull(previewBody.get("preflight"));

		// 6. tools/call structured envelope (dmn_counterfactual)
		Map<String, Object> cfRes = (Map<String, Object>) JsonCodec.parseObject(lines[6]).get("result");
		assertEquals(Boolean.FALSE, cfRes.get("isError"));
		Map<String, Object> cfBody = (Map<String, Object>) cfRes.get("structuredContent");
		assertEquals(Boolean.TRUE, cfBody.get("ok"));
		assertEquals("COUNTERFACTUAL_FOUND", cfBody.get("status"));
		assertEquals("Approved", cfBody.get("targetDecision"));

		// 7. Sandbox escape rejection envelope
		Map<String, Object> escapeRes = (Map<String, Object>) JsonCodec.parseObject(lines[7]).get("result");
		assertEquals(Boolean.TRUE, escapeRes.get("isError"));
		Map<String, Object> escapeBody = (Map<String, Object>) escapeRes.get("structuredContent");
		assertEquals("SANDBOX_VIOLATION", escapeBody.get("code"));
	}
}
