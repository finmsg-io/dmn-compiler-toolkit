package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.diff.DmnPolicyDiff;
import io.finmsg.dmn.compiler.diff.SimpleJsonParser;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Deterministic self-contained replay bundle ({@code replay-bundle/v1},
 * {@code R16-18}) allowing any reported policy diff case to be reproduced in a
 * clean environment.
 */
public final class DmnReplayBundle {

	public static final String SCHEMA_VERSION = "replay-bundle/v1";

	public record VerificationResult(boolean reproduced, String message, DmnPolicyDiff.Report replayedReport) {
	}

	private DmnReplayBundle() {
	}

	public static String createJson(String toolVersion, String baselineName, String baselineSource,
			String candidateName, String candidateSource, String fixtureJson, DmnPolicyDiff.Report report) {
		Map<String, Object> bundle = new LinkedHashMap<>();
		bundle.put("schemaVersion", SCHEMA_VERSION);
		bundle.put("toolVersion", toolVersion);
		bundle.put("baseline", Map.of("name", baselineName, "sha256", DmnPrReviewCard.sha256Hex(baselineSource),
				"source", baselineSource));
		bundle.put("candidate", Map.of("name", candidateName, "sha256", DmnPrReviewCard.sha256Hex(candidateSource),
				"source", candidateSource));
		bundle.put("fixture", Map.of("sha256", DmnPrReviewCard.sha256Hex(fixtureJson), "rawJson", fixtureJson));
		Map<String, Object> expected = new LinkedHashMap<>();
		expected.put("totalCases", report.totalCases());
		expected.put("unchangedCases", report.unchangedCases());
		expected.put("outputChangedCases", report.outputChangedCases());
		expected.put("traceChangedOnlyCases", report.traceChangedOnlyCases());
		expected.put("errorCases", report.errorCases());
		bundle.put("expectedSummary", expected);
		return DmnValueCodec.encodeJson(bundle);
	}

	@SuppressWarnings("unchecked")
	public static VerificationResult verify(String bundleJson) {
		Object parsed = SimpleJsonParser.parse(bundleJson);
		if (!(parsed instanceof Map<?, ?> root)) {
			return new VerificationResult(false, "Replay bundle must be a JSON object", null);
		}
		if (!SCHEMA_VERSION.equals(root.get("schemaVersion"))) {
			return new VerificationResult(false,
					"Unsupported replay bundle schemaVersion: " + root.get("schemaVersion"), null);
		}
		Map<String, Object> base = (Map<String, Object>) root.get("baseline");
		Map<String, Object> cand = (Map<String, Object>) root.get("candidate");
		Map<String, Object> fix = (Map<String, Object>) root.get("fixture");
		Map<String, Object> exp = (Map<String, Object>) root.get("expectedSummary");

		String baseSrc = String.valueOf(base.get("source"));
		String candSrc = String.valueOf(cand.get("source"));
		String fixRaw = String.valueOf(fix.get("rawJson"));

		if (!DmnPrReviewCard.sha256Hex(baseSrc).equals(base.get("sha256"))) {
			return new VerificationResult(false, "Baseline source SHA-256 mismatch", null);
		}
		if (!DmnPrReviewCard.sha256Hex(candSrc).equals(cand.get("sha256"))) {
			return new VerificationResult(false, "Candidate source SHA-256 mismatch", null);
		}
		if (!DmnPrReviewCard.sha256Hex(fixRaw).equals(fix.get("sha256"))) {
			return new VerificationResult(false, "Fixture SHA-256 mismatch", null);
		}

		DmnCompiler compiler = new DmnCompiler();
		DmnCompilationResult baseComp = compiler.compile(
				new DmnSource(DmnSourceId.of("memory:/" + base.get("name")), baseSrc.getBytes(StandardCharsets.UTF_8)));
		if (!baseComp.isSuccess()) {
			return new VerificationResult(false, "Baseline compile failed: " + baseComp.diagnostics(), null);
		}
		DmnCompilationResult candComp = compiler.compile(
				new DmnSource(DmnSourceId.of("memory:/" + cand.get("name")), candSrc.getBytes(StandardCharsets.UTF_8)));
		if (!candComp.isSuccess()) {
			return new VerificationResult(false, "Candidate compile failed: " + candComp.diagnostics(), null);
		}

		DmnFixture fixture = DmnFixtureLoader.parse(fixRaw, "replay-bundle.fixture.json");
		DmnPolicyDiff.Report replayed = DmnPolicyDiff.compare(baseComp.compiledModel().orElseThrow(),
				candComp.compiledModel().orElseThrow(), fixture.toReplayCases());

		boolean matches = replayed.totalCases() == ((Number) exp.get("totalCases")).intValue()
				&& replayed.unchangedCases() == ((Number) exp.get("unchangedCases")).intValue()
				&& replayed.outputChangedCases() == ((Number) exp.get("outputChangedCases")).intValue()
				&& replayed.traceChangedOnlyCases() == ((Number) exp.get("traceChangedOnlyCases")).intValue()
				&& replayed.errorCases() == ((Number) exp.get("errorCases")).intValue();

		return new VerificationResult(matches,
				matches
						? "Replay bundle reproduced identically."
						: "Replay summary differed from recorded bundle expectations.",
				replayed);
	}
}
