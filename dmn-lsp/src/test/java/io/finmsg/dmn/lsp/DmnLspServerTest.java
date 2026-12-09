package io.finmsg.dmn.lsp;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DmnLspServerTest {

	private static String frame(String json) {
		byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
		return "Content-Length: " + bytes.length + "\r\n\r\n" + json;
	}

	private static List<Map<String, Object>> readAllMessages(byte[] outBytes) throws IOException {
		BufferedInputStream bin = new BufferedInputStream(new ByteArrayInputStream(outBytes));
		List<Map<String, Object>> msgs = new ArrayList<>();
		while (true) {
			String body = DmnLspServer.readMessage(bin);
			if (body == null) {
				break;
			}
			msgs.add(JsonCodec.parseObject(body));
		}
		return msgs;
	}

	@Test
	@SuppressWarnings("unchecked")
	void endToEndLspSessionSupportsOverlaysDiagnosticsFormattingCompletionTestsAndCancellation() throws Exception {
		String ratesUri = "memory:/workspace/rates.decision";
		String policyUri = "memory:/workspace/policy.decision";

		String ratesDoc = """
				model Rates
				namespace "urn:lsp:rates"

				bkm MonthlyRate(annual: number): number
				  = annual / 12
				""";

		String policyValid = """
				// Policy header comment
				model Policy
				namespace "urn:lsp:policy"

				import Rates from "rates.decision" namespace "urn:lsp:rates"

				type tApplicant {
				  Age: number
				  Score: number
				}

				input Applicant: tApplicant
				input Principal: number

				decision Eligible: boolean
				  requires Applicant
				  = Applicant.Age >= 21 and Applicant.Score >= 650

				decision Monthly: number
				  requires Principal
				  uses Rates.MonthlyRate#bkm_MonthlyRate
				  = Principal * Rates.MonthlyRate(0.12)

				test "passes and fails" {
				  given Applicant = { Age: 30, Score: 700 }
				  given Principal = 1200
				  expect Eligible = true
				  expect Monthly = 12
				}
				""";

		String policyBrokenFeel = """
				model Policy
				namespace "urn:lsp:policy"

				input Principal: number
				decision Monthly: number
				  requires Principal
				  = Principal +
				""";

		StringBuilder wireIn = new StringBuilder();
		// 1. initialize
		wireIn.append(frame("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"));
		wireIn.append(frame("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}"));
		// 2. didOpen unsaved rates.decision + unsaved policy.decision (cross-file
		// overlay!)
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "method", "textDocument/didOpen", "params",
				Map.of("textDocument", Map.of("uri", ratesUri, "version", 1, "text", ratesDoc))))));
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "method", "textDocument/didOpen", "params",
				Map.of("textDocument", Map.of("uri", policyUri, "version", 1, "text", policyValid))))));
		// 3. formatting (preserves comment)
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 2, "method", "textDocument/formatting",
				"params", Map.of("textDocument", Map.of("uri", policyUri))))));
		// 4. completion after `Applicant.` on line 16 (0-based)
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 3, "method", "textDocument/completion",
				"params",
				Map.of("textDocument", Map.of("uri", policyUri), "position", Map.of("line", 16, "character", 14))))));
		// 5. executeCommand dmn.runTests
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 4, "method", "workspace/executeCommand",
				"params", Map.of("command", DmnLspServer.CMD_RUN_TESTS, "arguments", List.of(policyUri))))));
		// 6. cancelRequest before formatting request id=5
		wireIn.append(frame("{\"jsonrpc\":\"2.0\",\"method\":\"$/cancelRequest\",\"params\":{\"id\":5}}"));
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 5, "method", "textDocument/formatting",
				"params", Map.of("textDocument", Map.of("uri", policyUri))))));
		// 7. didChange with broken embedded FEEL -> live diagnostic on line 6 (0-based)
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "method", "textDocument/didChange", "params",
				Map.of("textDocument", Map.of("uri", policyUri, "version", 2), "contentChanges",
						List.of(Map.of("text", policyBrokenFeel)))))));
		// 8. shutdown + exit
		wireIn.append(frame("{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"shutdown\",\"params\":null}"));
		wireIn.append(frame("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));

		ByteArrayOutputStream wireOut = new ByteArrayOutputStream();
		DmnLspServer server = new DmnLspServer(
				new ByteArrayInputStream(wireIn.toString().getBytes(StandardCharsets.UTF_8)), wireOut);
		int exitCode = server.run();
		assertEquals(0, exitCode);

		List<Map<String, Object>> responses = readAllMessages(wireOut.toByteArray());

		// Check initialize response (id=1)
		Map<String, Object> initResp = responses.stream().filter(m -> Long.valueOf(1L).equals(m.get("id"))).findFirst()
				.orElseThrow(() -> new AssertionError("Missing id=1 in " + responses.size() + " responses: " + responses
						+ " raw=" + wireOut.toString(StandardCharsets.UTF_8)));
		Map<String, Object> caps = (Map<String, Object>) ((Map<String, Object>) initResp.get("result"))
				.get("capabilities");
		assertEquals(Boolean.TRUE, caps.get("documentFormattingProvider"));
		assertEquals(Boolean.TRUE, caps.get("hoverProvider"));
		assertEquals(Boolean.TRUE, caps.get("definitionProvider"));
		List<String> cmds = (List<String>) ((Map<String, Object>) caps.get("executeCommandProvider")).get("commands");
		assertTrue(cmds.containsAll(List.of(DmnLspServer.CMD_RUN_TESTS, DmnLspServer.CMD_COMPILE_DMNIR,
				DmnLspServer.CMD_EXPORT_DMN_XML, DmnLspServer.CMD_GET_DRG_GRAPH)));

		// Check policy v1 publishDiagnostics had 0 errors (overlay import worked!)
		Map<String, Object> policyV1Diag = responses.stream()
				.filter(m -> "textDocument/publishDiagnostics".equals(m.get("method")))
				.filter(m -> policyUri.equals(((Map<String, Object>) m.get("params")).get("uri")))
				.filter(m -> Long.valueOf(1L).equals(((Map<String, Object>) m.get("params")).get("version")))
				.findFirst().orElseThrow();
		assertTrue(((List<?>) ((Map<String, Object>) policyV1Diag.get("params")).get("diagnostics")).isEmpty());

		// Check formatting response (id=2) preserves `// Policy header comment`
		Map<String, Object> fmtResp = responses.stream().filter(m -> Long.valueOf(2L).equals(m.get("id"))).findFirst()
				.orElseThrow();
		List<Map<String, Object>> edits = (List<Map<String, Object>>) fmtResp.get("result");
		assertEquals(1, edits.size());
		assertTrue(((String) edits.getFirst().get("newText")).startsWith("// Policy header comment\n"));

		// Check dot-completion after `Applicant.` (id=3) returns Age and Score
		Map<String, Object> compResp = responses.stream().filter(m -> Long.valueOf(3L).equals(m.get("id"))).findFirst()
				.orElseThrow();
		List<String> labels = ((List<Map<String, Object>>) compResp.get("result")).stream()
				.map(i -> (String) i.get("label")).toList();
		assertEquals(List.of("Age", "Score"), labels);

		// Check inline test execution (id=4) passed using unsaved overlay import!
		Map<String, Object> testResp = responses.stream().filter(m -> Long.valueOf(4L).equals(m.get("id"))).findFirst()
				.orElseThrow();
		List<Map<String, Object>> testResults = (List<Map<String, Object>>) ((Map<String, Object>) testResp
				.get("result")).get("results");
		assertEquals(1, testResults.size());
		assertEquals(Boolean.TRUE, testResults.getFirst().get("passed"));

		// Check cancelled request (id=5) returned -32800
		Map<String, Object> cancelResp = responses.stream().filter(m -> Long.valueOf(5L).equals(m.get("id")))
				.findFirst().orElseThrow();
		assertEquals(-32800L, ((Map<String, Object>) cancelResp.get("error")).get("code"));

		// Check policy v2 publishDiagnostics reported embedded FEEL error on 0-based
		// line 6
		Map<String, Object> policyV2Diag = responses.stream()
				.filter(m -> "textDocument/publishDiagnostics".equals(m.get("method")))
				.filter(m -> policyUri.equals(((Map<String, Object>) m.get("params")).get("uri")))
				.filter(m -> Long.valueOf(2L).equals(((Map<String, Object>) m.get("params")).get("version")))
				.findFirst().orElseThrow();
		List<Map<String, Object>> diagsV2 = (List<Map<String, Object>>) ((Map<String, Object>) policyV2Diag
				.get("params")).get("diagnostics");
		assertFalse(diagsV2.isEmpty());
		Map<String, Object> range = (Map<String, Object>) diagsV2.getFirst().get("range");
		assertEquals(6L, ((Map<String, Object>) range.get("start")).get("line"));
	}

	@Test
	void discardsStaleDiagnosticVersion() {
		DmnLspWorkspace ws = new DmnLspWorkspace();
		String uri = "memory:/stale.decision";
		ws.open(uri, 1, "model M\nnamespace \"urn:m\"\ndecision D: number\n  = 1 +\n");
		ws.change(uri, 2, "model M\nnamespace \"urn:m\"\ndecision D: number\n  = 1 + 2\n");
		// Computing diagnostics for stale version 1 must be discarded
		assertTrue(ws.computeDiagnostics(uri, 1, () -> false).isEmpty());
		// Version 2 succeeds with 0 diagnostics
		var v2 = ws.computeDiagnostics(uri, 2, () -> false);
		assertTrue(v2.isPresent());
		assertTrue(v2.get().isEmpty());
	}

	@Test
	@SuppressWarnings("unchecked")
	void supportsHoverCrossFileDefinitionDrgPreviewWithStaleRetentionAndCompileExportCommands(@TempDir Path tempDir)
			throws Exception {
		String ratesUri = "memory:/phase2/rates.decision";
		String policyUri = "memory:/phase2/policy.decision";

		String ratesDoc = """
				model Rates
				namespace "urn:lsp:phase2:rates"

				bkm MonthlyRate(annual: number): number
				  = annual / 12
				""";

		String policyDoc = """
				model Policy
				namespace "urn:lsp:phase2:policy"

				import Rates from "rates.decision" namespace "urn:lsp:phase2:rates"

				type tScore = number constraint >= 0
				type tApplicant {
				  Age: number
				  Score: tScore
				}

				input Applicant: tApplicant
				input Principal: number

				decision Eligible: boolean
				  requires Applicant
				  = Applicant.Age >= 21 and Applicant.Score >= 650

				decision Monthly: number
				  requires Principal, Eligible
				  uses Rates.MonthlyRate#bkm_MonthlyRate
				  = if Eligible then Principal * Rates.MonthlyRate(0.12) else 0
				""";

		String policySyntaxError = """
				model Policy
				namespace "urn:lsp:phase2:policy"
				decision Broken:
				""";

		Path outDmnIr = tempDir.resolve("policy.dmnir");
		Path outXmlDir = tempDir.resolve("dmn-xml");

		StringBuilder wireIn = new StringBuilder();
		wireIn.append(frame("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"));
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "method", "textDocument/didOpen", "params",
				Map.of("textDocument", Map.of("uri", ratesUri, "version", 1, "text", ratesDoc))))));
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "method", "textDocument/didOpen", "params",
				Map.of("textDocument", Map.of("uri", policyUri, "version", 1, "text", policyDoc))))));

		// id=2: hover on imported BKM `MonthlyRate` in `Rates.MonthlyRate(0.12)` (line
		// 21, col 42)
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 2, "method", "textDocument/hover",
				"params",
				Map.of("textDocument", Map.of("uri", policyUri), "position", Map.of("line", 21, "character", 42))))));
		// id=3: hover on record field `Score` in `Applicant.Score` (line 16, col 40)
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 3, "method", "textDocument/hover",
				"params",
				Map.of("textDocument", Map.of("uri", policyUri), "position", Map.of("line", 16, "character", 40))))));
		// id=4: hover on constrained type `tScore` (line 5, col 7)
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 4, "method", "textDocument/hover",
				"params",
				Map.of("textDocument", Map.of("uri", policyUri), "position", Map.of("line", 5, "character", 7))))));
		// id=5: cross-file definition on imported BKM `Rates.MonthlyRate` (line 21, col
		// 42) -> rates.decision line 3
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 5, "method", "textDocument/definition",
				"params",
				Map.of("textDocument", Map.of("uri", policyUri), "position", Map.of("line", 21, "character", 42))))));
		// id=6: definition on import alias `Rates` (line 21, col 35) -> rates.decision
		// line 0
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 6, "method", "textDocument/definition",
				"params",
				Map.of("textDocument", Map.of("uri", policyUri), "position", Map.of("line", 21, "character", 35))))));
		// id=7: definition on record field `Score` in `Applicant.Score` (line 16, col
		// 40) -> policy.decision line 8
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 7, "method", "textDocument/definition",
				"params",
				Map.of("textDocument", Map.of("uri", policyUri), "position", Map.of("line", 16, "character", 40))))));
		// id=8: dmn/drgGraph on valid model (stale=false)
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 8, "method", "dmn/drgGraph", "params",
				Map.of("textDocument", Map.of("uri", policyUri))))));
		// id=9: compile DMNIR v1 via workspace/executeCommand
		wireIn.append(frame(JsonCodec.stringify(
				Map.of("jsonrpc", "2.0", "id", 9, "method", "workspace/executeCommand", "params", Map.of("command",
						DmnLspServer.CMD_COMPILE_DMNIR, "arguments", List.of(policyUri, outDmnIr.toString()))))));
		// id=10: export DMN 1.6 XML via workspace/executeCommand
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 10, "method", "workspace/executeCommand",
				"params", Map.of("command", DmnLspServer.CMD_EXPORT_DMN_XML, "arguments",
						List.of(policyUri, outXmlDir.toString(), "1.6"))))));
		// Introduce transient syntax error -> dmn/drgGraph (id=11) must retain
		// last-good graph with stale=true
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "method", "textDocument/didChange", "params",
				Map.of("textDocument", Map.of("uri", policyUri, "version", 2), "contentChanges",
						List.of(Map.of("text", policySyntaxError)))))));
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 11, "method", "dmn/drgGraph", "params",
				Map.of("textDocument", Map.of("uri", policyUri))))));
		wireIn.append(frame("{\"jsonrpc\":\"2.0\",\"id\":12,\"method\":\"shutdown\",\"params\":null}"));
		wireIn.append(frame("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));

		ByteArrayOutputStream wireOut = new ByteArrayOutputStream();
		DmnLspServer server = new DmnLspServer(
				new ByteArrayInputStream(wireIn.toString().getBytes(StandardCharsets.UTF_8)), wireOut);
		assertEquals(0, server.run());

		List<Map<String, Object>> responses = readAllMessages(wireOut.toByteArray());
		Map<Long, Map<String, Object>> byId = new LinkedHashMap<>();
		for (var m : responses) {
			if (m.get("id") instanceof Number n) {
				byId.put(n.longValue(), m);
			}
		}

		// Hover on imported BKM (id=2)
		Map<String, Object> hoverBkm = (Map<String, Object>) byId.get(2L).get("result");
		String bkmMd = (String) ((Map<String, Object>) hoverBkm.get("contents")).get("value");
		assertTrue(bkmMd.contains("bkm Rates.MonthlyRate(annual: number): number"), bkmMd);
		assertTrue(bkmMd.contains("Rates"), bkmMd);

		// Hover on record field (id=3)
		Map<String, Object> hoverField = (Map<String, Object>) byId.get(3L).get("result");
		String fieldMd = (String) ((Map<String, Object>) hoverField.get("contents")).get("value");
		assertTrue(fieldMd.contains("(field) tApplicant.Score: tScore"), fieldMd);

		// Hover on constrained type (id=4)
		Map<String, Object> hoverType = (Map<String, Object>) byId.get(4L).get("result");
		String typeMd = (String) ((Map<String, Object>) hoverType.get("contents")).get("value");
		assertTrue(typeMd.contains("constraint >= 0"), typeMd);

		// Cross-file definition on imported BKM (id=5) -> rates.decision line 3
		Map<String, Object> defBkm = (Map<String, Object>) byId.get(5L).get("result");
		assertEquals(ratesUri, defBkm.get("uri"));
		assertEquals(3L, ((Map<String, Object>) ((Map<String, Object>) defBkm.get("range")).get("start")).get("line"));

		// Cross-file definition on import alias (id=6) -> rates.decision line 0
		Map<String, Object> defAlias = (Map<String, Object>) byId.get(6L).get("result");
		assertEquals(ratesUri, defAlias.get("uri"));
		assertEquals(0L,
				((Map<String, Object>) ((Map<String, Object>) defAlias.get("range")).get("start")).get("line"));

		// Record field definition (id=7) -> policy.decision line 8
		Map<String, Object> defField = (Map<String, Object>) byId.get(7L).get("result");
		assertEquals(policyUri, defField.get("uri"));
		assertEquals(8L,
				((Map<String, Object>) ((Map<String, Object>) defField.get("range")).get("start")).get("line"));

		// DRG graph on valid model (id=8)
		Map<String, Object> drg = (Map<String, Object>) byId.get(8L).get("result");
		assertEquals("Policy", drg.get("modelName"));
		assertEquals(Boolean.FALSE, drg.get("stale"));
		String mermaid = (String) drg.get("mermaid");
		assertTrue(mermaid.startsWith("flowchart BT"), mermaid);
		assertTrue(mermaid.contains("-.->"), mermaid);
		assertTrue(mermaid.contains("-->"), mermaid);
		List<Map<String, Object>> nodes = (List<Map<String, Object>>) drg.get("nodes");
		Map<String, Object> importedNode = nodes.stream().filter(n -> "import:Rates:MonthlyRate".equals(n.get("id")))
				.findFirst().orElseThrow();
		assertEquals(ratesUri, importedNode.get("uri"));
		assertEquals("imported_bkm", importedNode.get("kind"));

		// Compile DMNIR v1 (id=9)
		Map<String, Object> compileRes = (Map<String, Object>) byId.get(9L).get("result");
		assertTrue(Files.isRegularFile(outDmnIr));
		assertTrue(((Number) compileRes.get("bytes")).intValue() > 0);
		String sha256 = (String) compileRes.get("sha256");
		assertTrue(sha256.startsWith("sha256:") && sha256.length() == 71, sha256);

		// Export DMN 1.6 XML (id=10)
		Map<String, Object> exportRes = (Map<String, Object>) byId.get(10L).get("result");
		assertEquals("DMN_1_6", exportRes.get("dmnVersion"));
		List<String> exportedFiles = (List<String>) exportRes.get("files");
		assertFalse(exportedFiles.isEmpty());
		for (String f : exportedFiles) {
			assertTrue(Files.isRegularFile(outXmlDir.resolve(f)), "Missing exported XML: " + f);
		}

		// DRG graph retains last-good graph on transient syntax error (id=11)
		Map<String, Object> staleDrg = (Map<String, Object>) byId.get(11L).get("result");
		assertEquals(Boolean.TRUE, staleDrg.get("stale"));
		assertEquals("Policy", staleDrg.get("modelName"));
		assertEquals(nodes.size(), ((List<?>) staleDrg.get("nodes")).size());
	}

	@Test
	void multiFileAdoptionExampleNavigationAndDrgWorkOnFilesystem() throws Exception {
		Path paymentFile = Path.of("..", "examples", "data-quality-adoption", "payment-quality-check.decision")
				.toAbsolutePath().normalize();
		Path dqLibFile = Path.of("..", "examples", "data-quality-adoption", "dq-library.decision").toAbsolutePath()
				.normalize();
		if (!Files.isRegularFile(paymentFile)) {
			return;
		}
		String paymentUri = paymentFile.toUri().toString();
		String dqLibUri = dqLibFile.toUri().toString();
		String text = Files.readString(paymentFile, StandardCharsets.UTF_8);

		DmnLspWorkspace ws = new DmnLspWorkspace();
		ws.open(paymentUri, 1, text);

		// Line 19 (0-based): ` = DQ.IsNonEmpty(Payment.Reference)`
		var hover = ws.hover(paymentUri, 19, 10, () -> false);
		assertTrue(hover.isPresent());
		assertTrue(hover.get().markdown().contains("bkm DQ.IsNonEmpty(val: string): boolean"), hover.get().markdown());

		var def = ws.definition(paymentUri, 19, 10, () -> false);
		assertTrue(def.isPresent());
		assertEquals(dqLibUri, def.get().uri());
		assertEquals(5, def.get().range().startLine()); // line 6 (1-based) in dq-library.decision

		var drg = ws.drgGraph(paymentUri, () -> false);
		assertTrue(drg.isPresent());
		assertFalse(drg.get().stale());
		assertEquals("PaymentQualityCheck", drg.get().modelName());
		assertTrue(drg.get().nodes().stream().anyMatch(n -> "decision:ReleaseDecision".equals(n.id())));
		assertTrue(drg.get().nodes().stream()
				.anyMatch(n -> "import:DQ:IsNonEmpty".equals(n.id()) && dqLibUri.equals(n.uri())));
	}

	@Test
	@SuppressWarnings("unchecked")
	void convertsDmnXmlAndDmnIrToDecisionDslViaExecuteCommand(@TempDir Path tempDir) throws Exception {
		String dsl = """
				model SimplePricing
				namespace "urn:lsp:convert:pricing"

				input Amount: number

				decision Discount: number
				  requires Amount
				  table first {
				    when Amount: number => result: number default 0
				    | >= 1000 | => 100
				    | - | => 0
				  }
				""";
		Path srcDecision = tempDir.resolve("pricing.decision");
		Files.writeString(srcDecision, dsl, StandardCharsets.UTF_8);
		String srcUri = srcDecision.toUri().toString();
		Path outDmnIr = tempDir.resolve("pricing.dmnir");
		Path outXmlDir = tempDir.resolve("xml-out");

		// Step 1: compile to .dmnir and export to .dmn XML via LSP workspace
		DmnLspWorkspace ws = new DmnLspWorkspace();
		ws.open(srcUri, 1, dsl);
		ws.compileDmnIr(srcUri, outDmnIr.toString());
		var exported = ws.exportDmnXml(srcUri, outXmlDir.toString(), "1.6");
		Path exportedDmn = outXmlDir.resolve(exported.rootDocument());
		assertTrue(Files.isRegularFile(exportedDmn));
		assertTrue(Files.isRegularFile(outDmnIr));

		// Step 2: invoke dmn.convertToDecision over JSON-RPC for both .dmn and .dmnir
		Path fromXmlOut = tempDir.resolve("from-xml.decision");
		Path fromDmnIrOut = tempDir.resolve("from-dmnir.decision");
		StringBuilder wireIn = new StringBuilder();
		wireIn.append(frame("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"));
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 2, "method", "workspace/executeCommand",
				"params", Map.of("command", DmnLspServer.CMD_CONVERT_TO_DECISION, "arguments",
						List.of(exportedDmn.toUri().toString(), fromXmlOut.toString()))))));
		wireIn.append(frame(JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 3, "method", "workspace/executeCommand",
				"params", Map.of("command", DmnLspServer.CMD_CONVERT_TO_DECISION, "arguments",
						List.of(outDmnIr.toUri().toString(), fromDmnIrOut.toString()))))));
		wireIn.append(frame("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"shutdown\",\"params\":null}"));
		wireIn.append(frame("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));

		ByteArrayOutputStream wireOut = new ByteArrayOutputStream();
		DmnLspServer server = new DmnLspServer(
				new ByteArrayInputStream(wireIn.toString().getBytes(StandardCharsets.UTF_8)), wireOut);
		assertEquals(0, server.run());

		List<Map<String, Object>> responses = readAllMessages(wireOut.toByteArray());
		Map<Long, Map<String, Object>> byId = new LinkedHashMap<>();
		for (var m : responses) {
			if (m.get("id") instanceof Number n) {
				byId.put(n.longValue(), m);
			}
		}

		Map<String, Object> xmlRes = (Map<String, Object>) byId.get(2L).get("result");
		assertEquals("dmn-xml", xmlRes.get("sourceKind"));
		assertTrue(Files.isRegularFile(fromXmlOut));
		String xmlDsl = Files.readString(fromXmlOut, StandardCharsets.UTF_8);
		assertTrue(xmlDsl.contains("decision Discount"), xmlDsl);
		assertTrue(xmlDsl.contains("table first"), xmlDsl);

		Map<String, Object> dmnIrRes = (Map<String, Object>) byId.get(3L).get("result");
		assertEquals("dmnir", dmnIrRes.get("sourceKind"));
		assertTrue(Files.isRegularFile(fromDmnIrOut));
		String dmnIrDsl = Files.readString(fromDmnIrOut, StandardCharsets.UTF_8);
		assertTrue(dmnIrDsl.contains("decision Discount"), dmnIrDsl);
		assertTrue(dmnIrDsl.contains("table first"), dmnIrDsl);

		// Both converted .decision files must compile cleanly with zero diagnostics
		DmnLspWorkspace verifyWs = new DmnLspWorkspace();
		verifyWs.open(fromXmlOut.toUri().toString(), 1, xmlDsl);
		assertTrue(verifyWs.computeDiagnostics(fromXmlOut.toUri().toString(), 1, () -> false).orElseThrow().isEmpty());
		verifyWs.open(fromDmnIrOut.toUri().toString(), 1, dmnIrDsl);
		assertTrue(
				verifyWs.computeDiagnostics(fromDmnIrOut.toUri().toString(), 1, () -> false).orElseThrow().isEmpty());
	}

	@Test
	void convertsChapter11LoanOriginationWithHyphenatedParameterNamesCleanly(@TempDir Path tempDir) throws Exception {
		Path ch11 = Path.of("..", "examples", "benchmark-models", "big-ch11-loan-origination.dmn").toAbsolutePath()
				.normalize();
		if (!Files.isRegularFile(ch11)) {
			return;
		}
		Path outDecision = tempDir.resolve("big-ch11-loan-origination.decision");
		DmnLspWorkspace ws = new DmnLspWorkspace();
		var converted = ws.convertToDecision(ch11.toUri().toString(), outDecision.toString());
		assertEquals("dmn-xml", converted.sourceKind());
		String dsl = Files.readString(outDecision, StandardCharsets.UTF_8);
		assertTrue(dsl.contains("Pre-Bureau Risk Category: Pre-bureau risk category"), dsl);

		String outUri = outDecision.toUri().toString();
		ws.open(outUri, 1, dsl);
		var diags = ws.computeDiagnostics(outUri, 1, () -> false).orElseThrow();
		assertEquals(List.of(), diags, () -> "Unexpected diagnostics: " + diags);
	}
}
