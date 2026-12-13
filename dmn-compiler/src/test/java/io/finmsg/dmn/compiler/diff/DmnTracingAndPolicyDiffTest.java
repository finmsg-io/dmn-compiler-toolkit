package io.finmsg.dmn.compiler.diff;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.*;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DmnTracingAndPolicyDiffTest {

	private static Path walkthroughDir() {
		Path direct = Path.of("examples/adoption-walkthrough");
		if (direct.toFile().isDirectory()) {
			return direct;
		}
		return Path.of("../examples/adoption-walkthrough");
	}

	private static DmnCompiledModel compile(Path file) {
		try {
			DmnSource source = new DmnSource(DmnSourceId.of(file.toUri().toString()),
					java.nio.file.Files.readAllBytes(file));
			DmnCompiler compiler = new DmnCompiler();
			DmnCompilationResult result = compiler.compile(source,
					new FilesystemDmnModelResolver(file.toAbsolutePath().getParent()), DmnCompilerOptions.optimized());
			assertThat(result.isSuccess()).as("Compilation diagnostics: %s", result.diagnostics()).isTrue();
			return result.compiledModel().orElseThrow();
		} catch (java.io.IOException ex) {
			throw new RuntimeException(ex);
		}
	}

	private static Map<String, Object> payment(String amount, String currency, String channel, String countryRisk,
			boolean sanctioned) {
		return Map.of("Payment", Map.of("Amount", new BigDecimal(amount), "Currency", currency, "Channel", channel,
				"CountryRisk", countryRisk, "Sanctioned", sanctioned));
	}

	@Test
	void adoptionAcceptanceScenarioTracingAndBoundedReplayDiff() {
		Path dir = walkthroughDir();
		DmnCompiledModel v1 = compile(dir.resolve("payment-release-v1.decision"));
		DmnCompiledModel v2 = compile(dir.resolve("payment-release-v2.decision"));

		// Verify overlapping FIRST rule trace on case-04-critical-overlap
		Map<String, Object> criticalInputs = payment("150000", "USD", "INSTANT", "HIGH", false);
		DmnNamedTracedResult tracedCritical = v1.evaluateWithTrace(criticalInputs);
		assertThat(tracedCritical.outputs().get("RiskTier")).isEqualTo("CRITICAL");
		assertThat(tracedCritical.outputs().get("ReleaseAction")).isEqualTo("BLOCK_AND_ESCALATE");
		assertThat(v1.evaluateDecision("ReleaseAction", criticalInputs)).isEqualTo("BLOCK_AND_ESCALATE");

		DmnNamedDecisionTrace riskTrace = tracedCritical.decision("RiskTier").orElseThrow();
		assertThat(riskTrace.matchedRuleIds()).containsExactly(0, 1, 2, 3);
		assertThat(riskTrace.selectedRuleIds()).containsExactly(0);

		List<DmnPolicyDiff.ReplayCase> dataset = List.of(
				new DmnPolicyDiff.ReplayCase("case-01-standard-small", payment("1000", "EUR", "SEPA", "LOW", false)),
				new DmnPolicyDiff.ReplayCase("case-02-instant-mid", payment("22000", "EUR", "INSTANT", "LOW", false)),
				new DmnPolicyDiff.ReplayCase("case-03-borderline-high", payment("45000", "EUR", "SEPA", "LOW", false)),
				new DmnPolicyDiff.ReplayCase("case-04-critical-overlap", criticalInputs),
				new DmnPolicyDiff.ReplayCase("case-05-sanctioned", payment("500", "EUR", "SEPA", "LOW", true)),
				new DmnPolicyDiff.ReplayCase("case-06-unsupported-ccy", payment("500", "JPY", "SEPA", "LOW", false)));

		DmnPolicyDiff.Report report = DmnPolicyDiff.compare(v1, v2, dataset);

		assertThat(report.totalCases()).isEqualTo(6);
		assertThat(report.outputChangedCases()).isEqualTo(2);
		assertThat(report.traceChangedOnlyCases()).isEqualTo(1);
		assertThat(report.unchangedCases()).isEqualTo(3);
		assertThat(report.errorCases()).isZero();
		assertThat(report.scopeDisclaimer()).contains("6 supplied dataset case(s)").contains("never universal");

		assertThat(report.cases().get(0).status()).isEqualTo(DmnPolicyDiff.CaseStatus.TRACE_CHANGED_ONLY);
		assertThat(report.cases().get(1).status()).isEqualTo(DmnPolicyDiff.CaseStatus.OUTPUT_CHANGED);
		assertThat(report.cases().get(2).status()).isEqualTo(DmnPolicyDiff.CaseStatus.OUTPUT_CHANGED);
		assertThat(report.cases().get(3).status()).isEqualTo(DmnPolicyDiff.CaseStatus.UNCHANGED);
		assertThat(report.cases().get(4).status()).isEqualTo(DmnPolicyDiff.CaseStatus.UNCHANGED);
		assertThat(report.cases().get(5).status()).isEqualTo(DmnPolicyDiff.CaseStatus.UNCHANGED);
	}

	@Test
	void replayDiffReportsErrorsSeparatelyAndUsesFeelAwareEquality() {
		assertThat(DmnPolicyDiff.feelEquals(new BigDecimal("1.0"), new BigDecimal("1.00"))).isTrue();
		assertThat(DmnPolicyDiff.feelEquals(null, null)).isTrue();
		assertThat(DmnPolicyDiff.feelEquals(null, "x")).isFalse();

		Path dir = walkthroughDir();
		DmnCompiledModel v1 = compile(dir.resolve("payment-release-v1.decision"));
		DmnCompiledModel v2 = compile(dir.resolve("payment-release-v2.decision"));

		// Missing required Payment input triggers ERROR status rather than
		// OUTPUT_CHANGED
		DmnPolicyDiff.Report report = DmnPolicyDiff.compare(v1, v2,
				List.of(new DmnPolicyDiff.ReplayCase("case-missing-input", Map.of())));
		assertThat(report.errorCases()).isEqualTo(1);
		assertThat(report.outputChangedCases()).isZero();
		assertThat(report.cases().getFirst().status()).isEqualTo(DmnPolicyDiff.CaseStatus.ERROR);
		assertThat(report.cases().getFirst().baselineError()).isPresent();
	}

	@Test
	void cliEvalWithTraceAndDiffWorkEndToEndOnAcceptanceScenario() {
		Path dir = walkthroughDir();
		var evalOut = new java.io.ByteArrayOutputStream();
		var evalErr = new java.io.ByteArrayOutputStream();
		int evalCode = new io.finmsg.dmn.compiler.cli.DmnDslCli(new java.io.PrintStream(evalOut),
				new java.io.PrintStream(evalErr))
				.run(new String[]{"eval", dir.resolve("payment-release-v1.decision").toString(), "--input",
						"{\"Payment\":{\"Amount\":150000,\"Currency\":\"USD\",\"Channel\":\"INSTANT\",\"CountryRisk\":\"HIGH\",\"Sanctioned\":false}}",
						"--trace", "--format", "json"});
		assertThat(evalCode).as("stderr: %s", evalErr).isZero();
		String evalJson = evalOut.toString();
		assertThat(evalJson).contains("\"BLOCK_AND_ESCALATE\"").contains("\"matchedRuleIds\":[0, 1, 2, 3]")
				.contains("\"selectedRuleIds\":[0]");

		var diffOut = new java.io.ByteArrayOutputStream();
		var diffErr = new java.io.ByteArrayOutputStream();
		int diffCode = new io.finmsg.dmn.compiler.cli.DmnDslCli(new java.io.PrintStream(diffOut),
				new java.io.PrintStream(diffErr))
				.run(new String[]{"diff", dir.resolve("payment-release-v1.decision").toString(),
						dir.resolve("payment-release-v2.decision").toString(), "--dataset",
						dir.resolve("dataset.json").toString(), "--format", "json"});
		assertThat(diffCode).as("stderr: %s", diffErr).isZero();
		String diffJson = diffOut.toString();
		assertThat(diffJson).contains("\"ok\":true,\"exitCode\":0").contains("\"totalCases\":6")
				.contains("\"outputChangedCases\":2").contains("\"traceChangedOnlyCases\":1")
				.contains("\"unchangedCases\":3").contains("\"errorCases\":0").contains("\"baselineDependencies\":")
				.contains("\"candidateDependencies\":");
	}

	@Test
	void evaluateWithTraceIgnoresDecisionOverridesJustLikeNormalEvaluation() {
		Path dir = walkthroughDir();
		DmnCompiledModel v1 = compile(dir.resolve("payment-release-v1.decision"));

		Map<String, Object> withDecisionKey = new java.util.LinkedHashMap<>(
				payment("1000", "EUR", "SEPA", "LOW", false));
		withDecisionKey.put("RiskTier", "CRITICAL");

		Object normalAction = v1.evaluateDecision("ReleaseAction", withDecisionKey);
		Object tracedAction = v1.evaluateWithTrace(withDecisionKey).outputs().get("ReleaseAction");
		assertThat(normalAction).isEqualTo("AUTO_RELEASE");
		assertThat(tracedAction).isEqualTo(normalAction);
	}

	@Test
	void cliDiffJsonReportsFailureStatusWhenDatasetHasErrors(@org.junit.jupiter.api.io.TempDir Path tempDir)
			throws Exception {
		Path dir = walkthroughDir();
		Path badDataset = tempDir.resolve("bad-dataset.json");
		java.nio.file.Files.writeString(badDataset, "[{\"id\":\"missing-payment\",\"inputs\":{}}]");

		var diffOut = new java.io.ByteArrayOutputStream();
		var diffErr = new java.io.ByteArrayOutputStream();
		int diffCode = new io.finmsg.dmn.compiler.cli.DmnDslCli(new java.io.PrintStream(diffOut),
				new java.io.PrintStream(diffErr))
				.run(new String[]{"diff", dir.resolve("payment-release-v1.decision").toString(),
						dir.resolve("payment-release-v2.decision").toString(), "--dataset", badDataset.toString(),
						"--format", "json"});
		assertThat(diffCode).isEqualTo(1);
		assertThat(diffOut.toString()).contains("\"ok\":false,\"exitCode\":1").contains("\"errorCases\":1");
	}
}
