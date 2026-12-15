package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.diff.DmnPolicyDiff;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Deterministic, business-readable PR review Markdown card renderer
 * ({@code dmnc diff --format pr-md}, {@code R16-18}).
 */
public final class DmnPrReviewCard {

	private DmnPrReviewCard() {
	}

	public static String render(String baselineLabel, String baselineSha256, String candidateLabel,
			String candidateSha256, String fixtureLabel, String fixtureSha256, DmnPolicyDiff.Report report) {
		StringBuilder sb = new StringBuilder();
		sb.append("## Decision Policy Change Review\n\n");
		sb.append("| Artifact | Identifier | SHA-256 |\n");
		sb.append("| --- | --- | --- |\n");
		sb.append("| Baseline | `").append(baselineLabel).append("` | `").append(shortHash(baselineSha256))
				.append("` |\n");
		sb.append("| Candidate | `").append(candidateLabel).append("` | `").append(shortHash(candidateSha256))
				.append("` |\n");
		sb.append("| Fixture | `").append(fixtureLabel).append("` | `").append(shortHash(fixtureSha256))
				.append("` |\n\n");

		sb.append("### Impact Summary\n\n");
		sb.append("| Metric | Count |\n");
		sb.append("| --- | ---: |\n");
		sb.append("| Total cases | ").append(report.totalCases()).append(" |\n");
		sb.append("| Output changed | **").append(report.outputChangedCases()).append("** |\n");
		sb.append("| Trace changed only | ").append(report.traceChangedOnlyCases()).append(" |\n");
		sb.append("| Unchanged | ").append(report.unchangedCases()).append(" |\n");
		sb.append("| Evaluation errors | **").append(report.errorCases()).append("** |\n\n");

		List<DmnPolicyDiff.CaseResult> changed = report.cases().stream()
				.filter(c -> c.status() != DmnPolicyDiff.CaseStatus.UNCHANGED).toList();
		if (!changed.isEmpty()) {
			sb.append("### Changed & Error Cases\n\n");
			sb.append("| Case ID | Status | Decision | Baseline -> Candidate | Selected Rules |\n");
			sb.append("| --- | --- | --- | --- | --- |\n");
			for (DmnPolicyDiff.CaseResult cr : changed) {
				if (cr.status() == DmnPolicyDiff.CaseStatus.ERROR) {
					String err = cr.baselineError().orElse("")
							+ (cr.candidateError().isPresent() ? " / " + cr.candidateError().get() : "");
					sb.append("| `").append(cr.caseId()).append("` | `ERROR` | — | `").append(escapePipe(err.trim()))
							.append("` | — |\n");
					continue;
				}
				for (DmnPolicyDiff.DecisionDelta d : cr.decisionDeltas()) {
					sb.append("| `").append(cr.caseId()).append("` | `").append(cr.status().name()).append("` | `")
							.append(d.decisionName()).append("` | `")
							.append(escapePipe(DmnValueCodec.canonicalString(d.baselineValue()))).append("` -> `")
							.append(escapePipe(DmnValueCodec.canonicalString(d.candidateValue()))).append("` | `")
							.append(d.baselineSelectedRules()).append("` -> `").append(d.candidateSelectedRules())
							.append("` |\n");
				}
			}
			sb.append('\n');
		} else {
			sb.append("_No output, trace, or error deltas observed across the supplied cases._\n\n");
		}

		sb.append("> **Scope:** ").append(report.scopeDisclaimer()).append('\n');
		return sb.toString();
	}

	public static String sha256Hex(byte[] bytes) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			byte[] digest = md.digest(bytes);
			StringBuilder hex = new StringBuilder(digest.length * 2 + 7);
			hex.append("sha256:");
			for (byte b : digest) {
				hex.append(String.format(Locale.ROOT, "%02x", b));
			}
			return hex.toString();
		} catch (Exception ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		}
	}

	public static String sha256Hex(String text) {
		return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
	}

	private static String shortHash(String hash) {
		if (hash == null) {
			return "unknown";
		}
		return hash.length() > 19 ? hash.substring(0, 19) + "..." : hash;
	}

	private static String escapePipe(String s) {
		return s == null ? "" : s.replace("|", "\\|").replace("\n", " ");
	}
}
