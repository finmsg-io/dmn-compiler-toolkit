package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.diff.DmnPolicyDiff;
import java.util.*;

/**
 * Deterministic {@code .dmn-evidence.json} builder ({@code dmn.evidence/1},
 * {@code R16-18}) for CI and PR reviewers to verify policy-change outcomes
 * independently of prose.
 */
public final class DmnEvidenceReport {

	public static final String SCHEMA_VERSION = "dmn.evidence/1";

	private DmnEvidenceReport() {
	}

	public static Map<String, Object> build(String toolVersion, String baselineFile, String baselineSha256,
			String candidateFile, String candidateSha256, String fixtureFile, String fixtureSha256,
			DmnPolicyDiff.Report report, boolean gatePassed, String gatePolicy) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("schemaVersion", SCHEMA_VERSION);
		out.put("toolVersion", toolVersion);
		out.put("baseline", Map.of("file", baselineFile, "sha256", baselineSha256));
		out.put("candidate", Map.of("file", candidateFile, "sha256", candidateSha256));
		out.put("fixture", Map.of("file", fixtureFile, "sha256", fixtureSha256));
		Map<String, Object> counts = new LinkedHashMap<>();
		counts.put("totalCases", report.totalCases());
		counts.put("unchangedCases", report.unchangedCases());
		counts.put("outputChangedCases", report.outputChangedCases());
		counts.put("traceChangedOnlyCases", report.traceChangedOnlyCases());
		counts.put("errorCases", report.errorCases());
		out.put("counts", counts);
		out.put("gatePolicy", gatePolicy);
		out.put("gatePassed", gatePassed);
		out.put("scopeDisclaimer", report.scopeDisclaimer());
		return out;
	}

	public static String toJson(Map<String, Object> evidence) {
		return DmnValueCodec.encodeJson(evidence);
	}
}
