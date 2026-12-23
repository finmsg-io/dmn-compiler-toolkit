package io.finmsg.dmn.compiler.importer;

import static org.junit.jupiter.api.Assertions.*;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.cli.DmnDslCli;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies {@link DmnKqlImporter} and {@code dmnc import --from kql}
 * ({@code IDEA-029} MVP): Sentinel case/in/between lifting, nested iff
 * flattening, stateful summarize boundary split, and end-to-end compilation +
 * evaluation.
 */
class DmnKqlImporterTest {

	@Test
	void liftsSentinelCaseInBetweenAndWhereIntoCompilingExecutableModel() {
		String kql = """
				let HighLimit = 50000;
				datatable(Amount: decimal, Country: string, Velocity24h: decimal)
				| extend RiskTier = case(
				    Amount > HighLimit and Country in ("KP", "IR", "SY"), "CRITICAL",
				    Velocity24h between (10 .. 50), "HIGH",
				    Amount <= 1000, "LOW",
				    "MEDIUM"
				)
				| where RiskTier in ("CRITICAL", "HIGH")
				""";

		DmnKqlImporter.ImportResult res = DmnKqlImporter.importKql(kql, "SentinelPaymentTriage");
		assertTrue(res.ok(), "Expected successful KQL import: " + res.diagnostics());
		assertEquals("SentinelPaymentTriage", res.modelName());
		assertTrue(res.dsl().contains("table first"), res.dsl());
		assertTrue(res.dsl().contains("decision RiskTier: string"), res.dsl());
		assertTrue(res.dsl().contains("decision AlertTriggered: boolean"), res.dsl());

		// Must compile cleanly with zero errors and evaluate accurately
		DmnSource src = new DmnSource(DmnSourceId.of("urn:test:sentinel.decision"),
				res.dsl().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult comp = new DmnCompiler().compile(src);
		assertTrue(comp.isSuccess(), "Lifted .decision failed to compile: " + comp.diagnostics() + "\n" + res.dsl());

		DmnCompiledModel model = comp.compiledModel().orElseThrow();
		assertEquals("CRITICAL", model.evaluateDecision("RiskTier",
				Map.of("Amount", new BigDecimal("75000"), "Country", "KP", "Velocity24h", BigDecimal.ONE)));
		assertEquals(Boolean.TRUE, model.evaluateDecision("AlertTriggered",
				Map.of("Amount", new BigDecimal("75000"), "Country", "KP", "Velocity24h", BigDecimal.ONE)));
		assertEquals("HIGH", model.evaluateDecision("RiskTier",
				Map.of("Amount", new BigDecimal("2000"), "Country", "US", "Velocity24h", BigDecimal.valueOf(25))));
		assertEquals("LOW", model.evaluateDecision("RiskTier",
				Map.of("Amount", new BigDecimal("500"), "Country", "US", "Velocity24h", BigDecimal.ONE)));
		assertEquals(Boolean.FALSE, model.evaluateDecision("AlertTriggered",
				Map.of("Amount", new BigDecimal("500"), "Country", "US", "Velocity24h", BigDecimal.ONE)));
	}

	@Test
	void splitsStatefulSummarizeIntoUpstreamFeaturePrepWithDiagnostic(@TempDir Path tmp) throws Exception {
		String kql = """
				SecurityEvent
				| summarize FailedLogins = count() by Account, bin(TimeGenerated, 1h)
				| extend Severity = iff(FailedLogins >= 20, "HIGH", iff(FailedLogins >= 5, "MEDIUM", "LOW"))
				""";

		Path kqlFile = tmp.resolve("login-triage.kql");
		Path outFile = tmp.resolve("login-triage.decision");
		Files.writeString(kqlFile, kql, StandardCharsets.UTF_8);

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		int rc = new DmnDslCli(new PrintStream(out, true, StandardCharsets.UTF_8),
				new PrintStream(err, true, StandardCharsets.UTF_8))
				.run(new String[]{"import", kqlFile.toString(), "--from", "kql", "--out", outFile.toString(),
						"--verify-cpsat", "--format", "json"});
		assertEquals(0, rc, err.toString(StandardCharsets.UTF_8));
		String json = out.toString(StandardCharsets.UTF_8);
		assertTrue(json.contains("\"ok\":true"), json);
		assertTrue(json.contains("\"cpsatAudit\""), json);
		assertTrue(json.contains("summarize"), json);
		assertTrue(Files.isRegularFile(outFile));

		String dsl = Files.readString(outFile, StandardCharsets.UTF_8);
		DmnSource src = new DmnSource(DmnSourceId.of(outFile.toUri().toString()), dsl.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult comp = new DmnCompiler().compile(src);
		assertTrue(comp.isSuccess(), "Lifted iff chain failed to compile: " + comp.diagnostics() + "\n" + dsl);
		DmnCompiledModel model = comp.compiledModel().orElseThrow();
		assertEquals("HIGH", model.evaluateDecision("Severity", Map.of("FailedLogins", BigDecimal.valueOf(25))));
		assertEquals("MEDIUM", model.evaluateDecision("Severity", Map.of("FailedLogins", BigDecimal.valueOf(7))));
		assertEquals("LOW", model.evaluateDecision("Severity", Map.of("FailedLogins", BigDecimal.ONE)));
	}

	@Test
	void liftsLetHelperFunctionIntoBkmAndEvaluates() {
		String kql = """
				let IsSanctioned = (amt: decimal, ctry: string) { amt >= 10000 and ctry in ("KP", "IR", "SY") };
				datatable(Amount: decimal, Country: string)
				| extend Flagged = IsSanctioned(Amount, Country)
				| extend Action = iff(Flagged == true, "BLOCK", "ALLOW")
				""";

		DmnKqlImporter.ImportResult res = DmnKqlImporter.importKql(kql, "SanctionsHelperPolicy");
		assertTrue(res.ok(), "Expected successful KQL import with let-function: " + res.diagnostics());
		assertTrue(res.dsl().contains("bkm IsSanctioned("), res.dsl());
		assertTrue(res.dsl().contains("uses IsSanctioned"), res.dsl());

		DmnSource src = new DmnSource(DmnSourceId.of("urn:test:kql-bkm.decision"),
				res.dsl().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult comp = new DmnCompiler().compile(src);
		assertTrue(comp.isSuccess(), "Lifted BKM model failed to compile: " + comp.diagnostics() + "\n" + res.dsl());

		DmnCompiledModel model = comp.compiledModel().orElseThrow();
		assertEquals(Boolean.TRUE,
				model.evaluateDecision("Flagged", Map.of("Amount", new BigDecimal("25000"), "Country", "KP")));
		assertEquals("BLOCK",
				model.evaluateDecision("Action", Map.of("Amount", new BigDecimal("25000"), "Country", "KP")));
		assertEquals(Boolean.FALSE,
				model.evaluateDecision("Flagged", Map.of("Amount", new BigDecimal("500"), "Country", "KP")));
		assertEquals("ALLOW",
				model.evaluateDecision("Action", Map.of("Amount", new BigDecimal("500"), "Country", "US")));
	}

	@Test
	void liftsFifteenRuleSentinelAndAdxCorpusCleanly() {
		record CorpusRule(String name, String kql, String targetDecision, Map<String, Object> positiveInputs,
				Object expectedPositive, Map<String, Object> negativeInputs, Object expectedNegative) {
		}

		java.util.List<CorpusRule> corpus = java.util.List.of(
				// 1. Brute-force login detection
				new CorpusRule("BruteForceLogin",
						"""
								datatable(FailedAttempts: decimal, IsAdmin: bool)
								| extend Severity = case(FailedAttempts >= 20 and IsAdmin == true, "CRITICAL", FailedAttempts >= 10, "HIGH", "LOW")
								""",
						"Severity", Map.of("FailedAttempts", BigDecimal.valueOf(25), "IsAdmin", true), "CRITICAL",
						Map.of("FailedAttempts", BigDecimal.valueOf(2), "IsAdmin", false), "LOW"),
				// 2. Impossible travel velocity
				new CorpusRule("ImpossibleTravel",
						"""
								datatable(SpeedKmh: decimal, CountryChanged: bool)
								| extend Alert = case(SpeedKmh > 900 and CountryChanged == true, "BLOCK", SpeedKmh > 500, "REVIEW", "ALLOW")
								""",
						"Alert", Map.of("SpeedKmh", BigDecimal.valueOf(1200), "CountryChanged", true), "BLOCK",
						Map.of("SpeedKmh", BigDecimal.valueOf(80), "CountryChanged", false), "ALLOW"),
				// 3. Payment sanctions & amount triage
				new CorpusRule("PaymentSanctions",
						"""
								let Threshold = 10000;
								datatable(Amount: decimal, DestCountry: string)
								| extend Decision = case(DestCountry in ("KP", "IR", "SY"), "BLOCK", Amount >= Threshold, "HOLD", "CLEAR")
								""",
						"Decision", Map.of("Amount", BigDecimal.valueOf(500), "DestCountry", "IR"), "BLOCK",
						Map.of("Amount", BigDecimal.valueOf(500), "DestCountry", "DE"), "CLEAR"),
				// 4. Data exfiltration egress bytes
				new CorpusRule("DataExfiltration",
						"""
								datatable(BytesOutMb: decimal, ExternalDest: bool)
								| extend Risk = iff(BytesOutMb >= 500 and ExternalDest == true, "CRITICAL", iff(BytesOutMb >= 100, "MEDIUM", "LOW"))
								""",
						"Risk", Map.of("BytesOutMb", BigDecimal.valueOf(750), "ExternalDest", true), "CRITICAL",
						Map.of("BytesOutMb", BigDecimal.valueOf(15), "ExternalDest", false), "LOW"),
				// 5. Privilege escalation role grant
				new CorpusRule("PrivilegeEscalation",
						"""
								datatable(TargetRole: string, ApprovedTicket: bool)
								| extend Action = case(TargetRole in ("GlobalAdmin", "SecurityAdmin") and ApprovedTicket == false, "REVOKE", "ALLOW")
								""",
						"Action", Map.of("TargetRole", "GlobalAdmin", "ApprovedTicket", false), "REVOKE",
						Map.of("TargetRole", "Reader", "ApprovedTicket", true), "ALLOW"),
				// 6. MFA fatigue / bypass attempt
				new CorpusRule("MfaFatigue",
						"""
								datatable(MfaPrompts10m: decimal, MfaSuccess: bool)
								| extend Status = case(MfaPrompts10m >= 8 and MfaSuccess == true, "COMPROMISED", MfaPrompts10m >= 5, "SUSPICIOUS", "NORMAL")
								""",
						"Status", Map.of("MfaPrompts10m", BigDecimal.valueOf(10), "MfaSuccess", true), "COMPROMISED",
						Map.of("MfaPrompts10m", BigDecimal.ONE, "MfaSuccess", true), "NORMAL"),
				// 7. Suspicious process risk score bands
				new CorpusRule("ProcessRiskBand",
						"""
								datatable(Score: decimal)
								| extend Band = case(Score between (80 .. 100), "CRITICAL", Score between (50 .. 79), "HIGH", Score between (20 .. 49), "MEDIUM", "LOW")
								""",
						"Band", Map.of("Score", BigDecimal.valueOf(88)), "CRITICAL",
						Map.of("Score", BigDecimal.valueOf(10)), "LOW"),
				// 8. Dormant account wakeup
				new CorpusRule("DormantAccountWakeup", """
						datatable(DaysInactive: decimal, OffHours: bool)
						| extend AlertTriggered = DaysInactive >= 90 and OffHours == true
						""", "AlertTriggered", Map.of("DaysInactive", BigDecimal.valueOf(120), "OffHours", true), true,
						Map.of("DaysInactive", BigDecimal.valueOf(5), "OffHours", false), false),
				// 9. API rate limit abuse
				new CorpusRule("ApiRateAbuse",
						"""
								datatable(RequestsPerMin: decimal, Tier: string)
								| extend Throttle = case(Tier == "FREE" and RequestsPerMin > 60, "DROP", Tier == "PRO" and RequestsPerMin > 600, "DROP", "PASS")
								""",
						"Throttle", Map.of("RequestsPerMin", BigDecimal.valueOf(120), "Tier", "FREE"), "DROP",
						Map.of("RequestsPerMin", BigDecimal.valueOf(120), "Tier", "PRO"), "PASS"),
				// 10. DNS tunneling entropy check
				new CorpusRule("DnsTunneling",
						"""
								datatable(LabelLength: decimal, QueryCount: decimal)
								| extend Verdict = case(LabelLength > 50 and QueryCount > 100, "TUNNEL", LabelLength > 40, "WATCH", "BENIGN")
								""",
						"Verdict", Map.of("LabelLength", BigDecimal.valueOf(62), "QueryCount", BigDecimal.valueOf(250)),
						"TUNNEL", Map.of("LabelLength", BigDecimal.valueOf(12), "QueryCount", BigDecimal.valueOf(5)),
						"BENIGN"),
				// 11. Crypto mining CPU + GPU spike
				new CorpusRule("CryptoMining", """
						datatable(CpuPct: decimal, StratumPort: bool)
						| extend Finding = iff(CpuPct >= 90 and StratumPort == true, "MALICIOUS", "CLEAN")
						""", "Finding", Map.of("CpuPct", BigDecimal.valueOf(96), "StratumPort", true), "MALICIOUS",
						Map.of("CpuPct", BigDecimal.valueOf(40), "StratumPort", false), "CLEAN"),
				// 12. Lateral movement SMB fan-out
				new CorpusRule("LateralMovementSmb",
						"""
								datatable(DistinctHosts: decimal, Port: decimal)
								| extend Tier = case(Port == 445 and DistinctHosts >= 15, "HIGH", Port == 445 and DistinctHosts >= 5, "MEDIUM", "LOW")
								""",
						"Tier", Map.of("DistinctHosts", BigDecimal.valueOf(20), "Port", BigDecimal.valueOf(445)),
						"HIGH", Map.of("DistinctHosts", BigDecimal.valueOf(2), "Port", BigDecimal.valueOf(443)), "LOW"),
				// 13. Cloud storage public exposure
				new CorpusRule("PublicBucketExposure",
						"""
								datatable(IsPublic: bool, Classification: string)
								| extend Action = case(IsPublic == true and Classification in ("RESTRICTED", "PII"), "QUARANTINE", IsPublic == true, "NOTIFY", "OK")
								""",
						"Action", Map.of("IsPublic", true, "Classification", "PII"), "QUARANTINE",
						Map.of("IsPublic", false, "Classification", "PUBLIC"), "OK"),
				// 14. Wire transfer structuring / smurfing
				new CorpusRule("WireStructuring", """
						datatable(TxAmount: decimal, Count24h: decimal)
						| extend SarFlag = case(TxAmount between (9000 .. 9999) and Count24h >= 3, "FILE_SAR", "NONE")
						""", "SarFlag", Map.of("TxAmount", BigDecimal.valueOf(9500), "Count24h", BigDecimal.valueOf(4)),
						"FILE_SAR", Map.of("TxAmount", BigDecimal.valueOf(200), "Count24h", BigDecimal.ONE), "NONE"),
				// 15. Stateful summarize split + downstream where filter
				new CorpusRule("SummarizeAlertFilter", """
						SigninLogs
						| summarize FailCount = count() by UserPrincipalName
						| extend RiskLevel = case(FailCount >= 50, "CRITICAL", FailCount >= 15, "HIGH", "LOW")
						| where RiskLevel in ("CRITICAL", "HIGH")
						""", "AlertTriggered", Map.of("FailCount", BigDecimal.valueOf(60)), true,
						Map.of("FailCount", BigDecimal.valueOf(3)), false));

		assertEquals(15, corpus.size());
		DmnCompiler compiler = new DmnCompiler();
		for (CorpusRule rule : corpus) {
			DmnKqlImporter.ImportResult res = DmnKqlImporter.importKql(rule.kql(), rule.name());
			assertTrue(res.ok(), "Corpus rule '" + rule.name() + "' failed import: " + res.diagnostics());
			DmnSource src = new DmnSource(DmnSourceId.of("urn:corpus:" + rule.name() + ".decision"),
					res.dsl().getBytes(StandardCharsets.UTF_8));
			DmnCompilationResult comp = compiler.compile(src);
			assertTrue(comp.isSuccess(),
					"Corpus rule '" + rule.name() + "' failed compilation: " + comp.diagnostics() + "\n" + res.dsl());
			DmnCompiledModel model = comp.compiledModel().orElseThrow();
			assertEquals(rule.expectedPositive(), model.evaluateDecision(rule.targetDecision(), rule.positiveInputs()),
					"Corpus rule '" + rule.name() + "' positive mismatch");
			assertEquals(rule.expectedNegative(), model.evaluateDecision(rule.targetDecision(), rule.negativeInputs()),
					"Corpus rule '" + rule.name() + "' negative mismatch");
		}
	}
}
