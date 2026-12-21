package io.finmsg.dmn.lsp;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end tests covering:
 * <ul>
 * <li>{@code R16-14}: VS Code "Try this decision" LSP endpoints
 * ({@code dmn/evaluateDecision} with DRG-derived required inputs, rule-hit
 * trace, and null-origin summary; {@code dmn/compareScenario} for
 * duplicate-and-compare and pinned-baseline threshold diff).</li>
 * <li>{@code R16-15}: Plain-MCP Codex smoke workflow ({@code initialize},
 * {@code tools/list}, {@code dmn_check}, {@code dmn_evaluate} with trace,
 * {@code dmn_diff_policy} with {@code fixture/v1}, and malformed-fixture error
 * recovery).</li>
 * </ul>
 */
class DmnDevxLspAndCodexSmokeTest {

	private static final String POLICY_V1 = """
			model "LimitPolicy"
			namespace "urn:devx:limit:v1"

			input Amount: number
			input Tier: string

			decision Action: string
			  requires Amount, Tier
			  table first {
			    when Amount: number | Tier: string => result: string
			    | <= 10000 | "STANDARD" | => "AUTO_APPROVE"
			    | > 50000 | - | => "ESCALATE"
			  }
			""";

	private static final String POLICY_V2 = POLICY_V1.replace("<= 10000", "<= 20000");

	@Test
	@SuppressWarnings("unchecked")
	void lspTryDecisionNullOriginAndThresholdDiffWorkEndToEnd() {
		DmnLspWorkspace ws = new DmnLspWorkspace();
		String uri = "memory:/limit-policy.decision";
		ws.open(uri, 1, POLICY_V1);

		// 1. Try decision with valid match + DRG-derived required inputs + trace
		Map<String, Object> evalOk = ws.evaluateDecision(uri, "Action", Map.of("Amount", 5000, "Tier", "STANDARD"),
				() -> false);
		assertEquals(Boolean.TRUE, evalOk.get("ok"));
		assertEquals("AUTO_APPROVE", ((Map<String, Object>) evalOk.get("results")).get("Action"));
		List<Map<String, Object>> reqInputs = (List<Map<String, Object>>) evalOk.get("requiredInputs");
		Set<Object> reqNames = reqInputs.stream().map(m -> m.get("name")).collect(Collectors.toSet());
		assertEquals(Set.of("Amount", "Tier"), reqNames);
		assertTrue(((List<?>) evalOk.get("nullOrigins")).isEmpty());

		// 2. Null-origin summary when no table row matches and no default exists
		Map<String, Object> evalNull = ws.evaluateDecision(uri, "Action", Map.of("Amount", 15000, "Tier", "STANDARD"),
				() -> false);
		assertEquals(Boolean.TRUE, evalNull.get("ok"));
		assertNull(((Map<String, Object>) evalNull.get("results")).get("Action"));
		List<Map<String, Object>> nullOrigins = (List<Map<String, Object>>) evalNull.get("nullOrigins");
		assertEquals(1, nullOrigins.size());
		assertEquals("NO_MATCH_WITHOUT_DEFAULT", nullOrigins.getFirst().get("reason"));

		// 3. Duplicate-and-compare (same model, two input sets)
		Map<String, Object> dupCmp = ws.compareScenario(uri, Map.of("Amount", 5000, "Tier", "STANDARD"),
				Map.of("Amount", 75000, "Tier", "STANDARD"), null, () -> false);
		assertEquals(Boolean.TRUE, dupCmp.get("ok"));
		assertEquals("duplicate_and_compare", dupCmp.get("mode"));
		List<Map<String, Object>> dupDeltas = (List<Map<String, Object>>) dupCmp.get("deltas");
		assertEquals(1, dupDeltas.size());
		assertEquals("AUTO_APPROVE", dupDeltas.getFirst().get("baselineValue"));
		assertEquals("ESCALATE", dupDeltas.getFirst().get("candidateValue"));
		assertEquals(Boolean.TRUE, dupDeltas.getFirst().get("outputChanged"));

		// 4. Threshold diff (pinned v1 baseline vs. edited v2 in editor)
		ws.change(uri, 2, POLICY_V2);
		Map<String, Object> threshDiff = ws.compareScenario(uri, Map.of("Amount", 15000, "Tier", "STANDARD"),
				Map.of("Amount", 15000, "Tier", "STANDARD"), POLICY_V1, () -> false);
		assertEquals(Boolean.TRUE, threshDiff.get("ok"));
		assertEquals("threshold_diff", threshDiff.get("mode"));
		List<Map<String, Object>> threshDeltas = (List<Map<String, Object>>) threshDiff.get("deltas");
		assertNull(threshDeltas.getFirst().get("baselineValue"));
		assertEquals("AUTO_APPROVE", threshDeltas.getFirst().get("candidateValue"));
		assertEquals(Boolean.TRUE, threshDeltas.getFirst().get("outputChanged"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void codexPlainMcpSmokeWorkflowCheckEvalDiffAndMalformedFixtureRecovery(@TempDir Path workspace) throws Exception {
		Files.writeString(workspace.resolve("v1.decision"), POLICY_V1, StandardCharsets.UTF_8);
		Files.writeString(workspace.resolve("v2.decision"), POLICY_V2, StandardCharsets.UTF_8);
		Files.writeString(workspace.resolve("valid.fixture.json"), """
				{
				  "schemaVersion": "fixture/v1",
				  "cases": [
				    { "id": "small", "inputs": { "Amount": 5000, "Tier": "STANDARD" } },
				    { "id": "threshold", "inputs": { "Amount": 15000, "Tier": "STANDARD" } }
				  ]
				}
				""", StandardCharsets.UTF_8);
		Files.writeString(workspace.resolve("malformed.fixture.json"), """
				{
				  "schemaVersion": "fixture/v1",
				  "cases": [
				    { "id": "missing-inputs-case" }
				  ]
				}
				""", StandardCharsets.UTF_8);

		String requests = String.join("\n",
				JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize", "params",
						Map.of("protocolVersion", "2025-03-26"))),
				JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/list", "params", Map.of())),
				JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 3, "method", "tools/call", "params",
						Map.of("name", "dmn_check", "arguments", Map.of("path", "v1.decision")))),
				JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 4, "method", "tools/call", "params",
						Map.of("name", "dmn_evaluate", "arguments",
								Map.of("path", "v1.decision", "inputs", Map.of("Amount", 5000, "Tier", "STANDARD"),
										"trace", true)))),
				JsonCodec.stringify(Map.of("jsonrpc", "2.0", "id", 5, "method", "tools/call", "params",
						Map.of("name", "dmn_diff_policy", "arguments",
								Map.of("baselinePath", "v1.decision", "candidatePath", "v2.decision", "datasetPath",
										"malformed.fixture.json")))),
				JsonCodec
						.stringify(
								Map.of("jsonrpc", "2.0", "id", 6, "method", "tools/call", "params", Map.of("name",
										"dmn_diff_policy", "arguments", Map.of("baselinePath", "v1.decision",
												"candidatePath", "v2.decision", "datasetPath", "valid.fixture.json")))))
				+ "\n";

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		int rc = new DmnMcpServer(new ByteArrayInputStream(requests.getBytes(StandardCharsets.UTF_8)), out, workspace,
				false).run();
		assertEquals(0, rc);

		String[] lines = out.toString(StandardCharsets.UTF_8).trim().split("\n");
		assertEquals(6, lines.length);

		// 1. initialize
		Map<String, Object> initRes = (Map<String, Object>) JsonCodec.parseObject(lines[0]).get("result");
		assertEquals("2025-03-26", initRes.get("protocolVersion"));

		// 2. tools/list discovers all 15 tools
		List<?> tools = (List<?>) ((Map<String, Object>) JsonCodec.parseObject(lines[1]).get("result")).get("tools");
		assertEquals(15, tools.size());

		// 3. dmn_check passes
		Map<String, Object> checkRes = (Map<String, Object>) ((Map<String, Object>) JsonCodec.parseObject(lines[2])
				.get("result")).get("structuredContent");
		assertEquals(Boolean.TRUE, checkRes.get("ok"));

		// 4. dmn_evaluate with trace
		Map<String, Object> evalRes = (Map<String, Object>) ((Map<String, Object>) JsonCodec.parseObject(lines[3])
				.get("result")).get("structuredContent");
		assertEquals(Boolean.TRUE, evalRes.get("ok"));
		assertEquals("AUTO_APPROVE", ((Map<String, Object>) evalRes.get("results")).get("Action"));
		assertFalse(((List<?>) evalRes.get("trace")).isEmpty());

		// 5. Malformed fixture returns structured MALFORMED_FIXTURE_OR_USAGE error (and
		// server stays alive!)
		Map<String, Object> badRes = (Map<String, Object>) JsonCodec.parseObject(lines[4]).get("result");
		assertEquals(Boolean.TRUE, badRes.get("isError"));
		Map<String, Object> badContent = (Map<String, Object>) badRes.get("structuredContent");
		assertEquals("MALFORMED_FIXTURE_OR_USAGE", badContent.get("outcome"));
		Map<String, Object> fixtureErr = (Map<String, Object>) badContent.get("fixtureError");
		assertEquals("malformed.fixture.json", fixtureErr.get("file"));
		assertEquals("$.cases[0].inputs", fixtureErr.get("fieldPath"));

		// 6. Error recovery: subsequent valid fixture/v1 diff succeeds on the same
		// stdio session
		Map<String, Object> diffRes = (Map<String, Object>) ((Map<String, Object>) JsonCodec.parseObject(lines[5])
				.get("result")).get("structuredContent");
		assertEquals(Boolean.TRUE, diffRes.get("ok"));
		assertEquals("fixture/v1", diffRes.get("fixtureSchema"));
		assertEquals(1, ((Number) diffRes.get("outputChangedCases")).intValue());
		assertEquals(1, ((Number) diffRes.get("unchangedCases")).intValue());
	}

	@Test
	@SuppressWarnings("unchecked")
	void p1LspEndpointsCoverSchemaStepperCoveragePreflightSanitizeAndOverlaps() {
		DmnLspWorkspace ws = new DmnLspWorkspace();
		String uri = "memory:/p1-policy.decision";
		ws.open(uri, 1, POLICY_V1);

		Map<String, Object> schema = ws.inputSchema(uri, "Action", () -> false);
		assertEquals(Boolean.TRUE, schema.get("ok"));
		assertEquals(2, ((List<?>) schema.get("fields")).size());

		Map<String, Object> step = ws.stepBoundary(uri, Map.of("Tier", "STANDARD"), "Amount", "9999.99", "10000.01",
				"0.01", "Action", () -> false);
		assertEquals(Boolean.TRUE, step.get("ok"));
		assertEquals(List.of("10000.01"), step.get("flipValues"));

		Map<String, Object> cov = ws.ruleCoverage(uri, List.of(Map.of("Amount", 5000, "Tier", "STANDARD")),
				() -> false);
		assertEquals(Boolean.TRUE, cov.get("ok"));
		List<Map<String, Object>> markers = (List<Map<String, Object>>) cov.get("markers");
		assertEquals(2, markers.size());
		assertEquals("WINNING", markers.getFirst().get("status"));

		Map<String, Object> preflight = ws.targetPreflight(uri, "wasm", () -> false);
		assertEquals(Boolean.TRUE, preflight.get("ok"));
		assertEquals(Boolean.TRUE, preflight.get("compatible"));

		Map<String, Object> sanitized = ws.sanitizePayload(uri,
				"{\"Amount\": 1000, \"Tier\": \"bob@example.com\", \"ssn\": \"123-45-6789\"}", "c1", () -> false);
		assertEquals(Boolean.TRUE, sanitized.get("ok"));
		assertTrue(String.valueOf(sanitized.get("fixtureJson")).contains("[REDACTED_EMAIL]"));

		Map<String, Object> synth = ws.synthesizeTarget(uri, "Action", 0, "AUTO_APPROVE", () -> false);
		assertEquals(Boolean.TRUE, synth.get("ok"));
		assertEquals("RUNTIME_CONFIRMED", synth.get("status"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void p2LspAuthoringSignatureHelpReferencesRenameAndCodeActionWorkAcrossOverlays() {
		DmnLspWorkspace ws = new DmnLspWorkspace();
		String libUri = "memory:/rates.decision";
		ws.open(libUri, 1, """
				model "Rates"
				namespace "urn:p2:rates"

				bkm CalcFee(amount: number, rate: number): number =
				  amount * rate
				""");
		String mainUri = "memory:/main.decision";
		ws.open(mainUri, 1, """
				model "Main"
				namespace "urn:p2:main"

				input Amount: number
				decision Fee: number
				  requires Amount
				  = CalcFee(Amount, 0.05)
				""");

		// 1. signatureHelp on CalcFee(Amount, |
		Map<String, Object> sig = ws.signatureHelp(mainUri, 6, 20, () -> false);
		assertNotNull(sig);
		assertEquals(1, sig.get("activeParameter"));
		List<Map<String, Object>> sigs = (List<Map<String, Object>>) sig.get("signatures");
		assertTrue(
				String.valueOf(sigs.getFirst().get("label")).contains("CalcFee(amount: number, rate: number): number"));

		// 2. references across open overlays for CalcFee
		List<Map<String, Object>> refs = ws.references(mainUri, 6, 6, () -> false);
		assertEquals(2, refs.size());

		// 3. rename CalcFee -> ComputeFee across both open documents
		Map<String, Object> renameEdit = ws.rename(mainUri, 6, 6, "ComputeFee", () -> false);
		assertNotNull(renameEdit);
		Map<String, Object> changes = (Map<String, Object>) renameEdit.get("changes");
		assertEquals(2, changes.size());

		// 4. codeAction quick fix for DSL-UNKNOWN-REF
		List<Map<String, Object>> actions = ws.codeActions(mainUri,
				List.of(Map.of("code", "DSL-UNKNOWN-REF", "message", "Unknown reference 'Currency'")), () -> false);
		assertEquals(1, actions.size());
		assertTrue(String.valueOf(actions.getFirst().get("title")).contains("Currency"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void p3LspCounterfactualAndTraceReplayWorkEndToEnd() {
		DmnLspWorkspace ws = new DmnLspWorkspace();
		String uri = "memory:/p3-policy.decision";
		ws.open(uri, 1, POLICY_V1);

		Map<String, Object> cf = ws.counterfactual(uri, Map.of("Amount", 75000, "Tier", "STANDARD"), "Action",
				"AUTO_APPROVE", List.of("Tier"), 128, () -> false);
		assertEquals(Boolean.TRUE, cf.get("ok"));
		assertEquals("COUNTERFACTUAL_FOUND", cf.get("status"));
		List<Map<String, Object>> changes = (List<Map<String, Object>>) cf.get("changedFields");
		assertEquals(1, changes.size());
		assertEquals("Amount", changes.getFirst().get("field"));

		Map<String, Object> replay = ws.traceReplay(uri, Map.of("Amount", 5000, "Tier", "STANDARD"), () -> false);
		assertEquals(Boolean.TRUE, replay.get("ok"));
		assertEquals("TRACE_REPLAY", replay.get("mode"));
		assertEquals(1, ((Number) replay.get("totalSteps")).intValue());

		// DEVX-17: dmn/previewTarget returns preflight compatibility + live code (or
		// clear classpath hint when generator JAR is not attached)
		Map<String, Object> preview = ws.previewTarget(uri, "kql", "tabular", "InputEvents", () -> false);
		assertEquals("kql", preview.get("target"));
		assertNotNull(preview.get("preflight"));
		assertEquals(Boolean.TRUE, ((Map<String, Object>) preview.get("preflight")).get("compatible"));
	}
}
