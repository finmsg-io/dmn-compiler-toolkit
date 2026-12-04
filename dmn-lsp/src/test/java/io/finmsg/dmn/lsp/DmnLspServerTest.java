package io.finmsg.dmn.lsp;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;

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
}
