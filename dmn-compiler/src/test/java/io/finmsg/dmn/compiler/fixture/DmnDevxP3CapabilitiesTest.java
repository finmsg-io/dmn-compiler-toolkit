package io.finmsg.dmn.compiler.fixture;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.cli.DmnDslCli;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end tests for {@code IDEA-027} {@code P3} bounded pilot
 * ({@code R16-23}): bounded counterfactual search (honoring
 * {@code immutableFields} and evaluation budget) and recorded trace replay.
 */
class DmnDevxP3CapabilitiesTest {

	private static final String POLICY = """
			model "LimitPolicy"
			namespace "urn:p3:limit"

			input Amount: number
			input CustomerTier: string

			decision ApprovalAction: string
			  requires Amount, CustomerTier
			  table first {
			    when Amount: number | CustomerTier: string => result: string default "MANUAL_REVIEW"
			    | <= 10000 | "STANDARD" | => "AUTO_APPROVE"
			    | <= 50000 | "VIP" | => "AUTO_APPROVE"
			    | > 50000 | - | => "ESCALATE"
			    | - | - | => "MANUAL_REVIEW"
			  }
			""";

	@Test
	void counterfactualFindsMinimalChangeHonorsImmutablesAndReportsBoundedMisses(@TempDir Path dir) throws Exception {
		DmnSource src = new DmnSource(DmnSourceId.of("memory:/limit.decision"),
				POLICY.getBytes(StandardCharsets.UTF_8));
		DmnModelResolver empty = new InMemoryDmnModelResolver(List.of());

		// Baseline (15000, STANDARD) -> MANUAL_REVIEW. Want AUTO_APPROVE!
		Map<String, Object> base = Map.of("Amount", new BigDecimal("15000"), "CustomerTier", "STANDARD");

		// 1. Minimal 1-field counterfactual when Amount is immutable -> must flip
		// CustomerTier to "VIP"
		DmnCounterfactualSearcher.CounterfactualResult cf = DmnCounterfactualSearcher.search(src, empty, base,
				"ApprovalAction", "AUTO_APPROVE", Set.of("Amount"), 128);
		assertThat(cf.status()).isEqualTo(DmnCounterfactualSearcher.Status.COUNTERFACTUAL_FOUND);
		assertThat(cf.changedFields()).hasSize(1);
		assertThat(cf.changedFields().getFirst().field()).isEqualTo("CustomerTier");
		assertThat(cf.changedFields().getFirst().toValue()).isEqualTo("VIP");

		// 2. ALREADY_SATISFIED when baseline already produces MANUAL_REVIEW
		DmnCounterfactualSearcher.CounterfactualResult already = DmnCounterfactualSearcher.search(src, empty, base,
				"ApprovalAction", "MANUAL_REVIEW", Set.of(), 64);
		assertThat(already.status()).isEqualTo(DmnCounterfactualSearcher.Status.ALREADY_SATISFIED);

		// 3. NOT_FOUND_WITHIN_BUDGET on unreachable output (never claims proof of
		// unreachability)
		DmnCounterfactualSearcher.CounterfactualResult miss = DmnCounterfactualSearcher.search(src, empty, base,
				"ApprovalAction", "IMPOSSIBLE_STATUS", Set.of(), 64);
		assertThat(miss.status()).isEqualTo(DmnCounterfactualSearcher.Status.NOT_FOUND_WITHIN_BUDGET);

		// 4. CLI dmnc counterfactual end-to-end
		Path file = Files.writeString(dir.resolve("limit.decision"), POLICY, StandardCharsets.UTF_8);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		int rc = new DmnDslCli(new PrintStream(out, true, StandardCharsets.UTF_8),
				new PrintStream(err, true, StandardCharsets.UTF_8))
				.run(new String[]{"counterfactual", file.toString(), "--decision", "ApprovalAction", "--target",
						"\"AUTO_APPROVE\"", "--input", "{\"Amount\":15000,\"CustomerTier\":\"STANDARD\"}",
						"--immutable", "Amount", "--format", "json"});
		assertThat(rc).isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(out.toString(StandardCharsets.UTF_8)).contains("\"status\":\"COUNTERFACTUAL_FOUND\"")
				.contains("\"field\":\"CustomerTier\"").contains("\"to\":\"VIP\"");
	}

	@Test
	void traceReplayRecordsOrderedFramesWithExplicitTraceReplayMode() {
		DmnCompilationResult comp = new DmnCompiler().compile(
				new DmnSource(DmnSourceId.of("memory:/limit.decision"), POLICY.getBytes(StandardCharsets.UTF_8)));
		assertThat(comp.isSuccess()).isTrue();
		DmnCompiledModel model = comp.compiledModel().orElseThrow();

		DmnTraceReplay.ReplaySession session = DmnTraceReplay.record(model,
				Map.of("Amount", new BigDecimal("5000"), "CustomerTier", "STANDARD"));
		assertThat(session.mode()).isEqualTo("TRACE_REPLAY");
		assertThat(session.totalSteps()).isEqualTo(1);
		assertThat(session.frames().getFirst().decisionName()).isEqualTo("ApprovalAction");
		assertThat(session.frames().getFirst().result()).isEqualTo("AUTO_APPROVE");
		assertThat(session.frames().getFirst().selectedRuleIds()).containsExactly(0);
	}
}
