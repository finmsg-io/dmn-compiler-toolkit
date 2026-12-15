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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end verification for {@code IDEA-027} {@code P1} capabilities
 * ({@code R16-16}..{@code R16-20}).
 */
class DmnDevxP1CapabilitiesTest {

	private static final String POLICY_V1 = """
			model "LimitPolicy"
			namespace "urn:p1:limit:v1"

			input Amount: number
			input CustomerTier: string

			decision ApprovalAction: string
			  requires Amount, CustomerTier
			  table first {
			    when Amount: number | CustomerTier: string => result: string default "MANUAL_REVIEW"
			    | <= 10000 | "STANDARD" | => "AUTO_APPROVE"
			    | <= 50000 | - | => "MANUAL_REVIEW"
			    | > 50000 | - | => "ESCALATE"
			  }
			""";

	private static final String POLICY_V2 = POLICY_V1.replace("<= 10000", "<= 20000");

	private static DmnCompiledModel compile(String dsl) {
		DmnCompilationResult res = new DmnCompiler()
				.compile(new DmnSource(DmnSourceId.of("memory:/limit.decision"), dsl.getBytes(StandardCharsets.UTF_8)));
		assertThat(res.isSuccess()).as("diagnostics: %s", res.diagnostics()).isTrue();
		return res.compiledModel().orElseThrow();
	}

	@Test
	void r1616InputSchemaAndExactDecimalBoundaryStepper() {
		DmnCompiledModel model = compile(POLICY_V1);

		Map<String, Object> schema = DmnInputSchema.derive(model, null);
		assertThat(schema.get("schemaVersion")).isEqualTo(DmnInputSchema.SCHEMA_VERSION);
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> fields = (List<Map<String, Object>>) schema.get("fields");
		assertThat(fields).extracting(f -> f.get("name")).containsExactlyInAnyOrder("Amount", "CustomerTier");

		// Exact decimal stepping across 10000.00 threshold with 0.01 step
		DmnBoundaryStepper.StepReport stepReport = DmnBoundaryStepper.step(model, Map.of("CustomerTier", "STANDARD"),
				"Amount", new BigDecimal("9999.99"), new BigDecimal("10000.02"), new BigDecimal("0.01"),
				"ApprovalAction");
		assertThat(stepReport.points()).hasSize(4);
		assertThat(stepReport.points().get(0).value()).isEqualByComparingTo("9999.99");
		assertThat(stepReport.points().get(1).value()).isEqualByComparingTo("10000.00");
		assertThat(stepReport.points().get(2).value()).isEqualByComparingTo("10000.01");
		assertThat(stepReport.points().get(2).outputFlipped()).isTrue();
		assertThat(stepReport.flipValues()).containsExactly(new BigDecimal("10000.01"));
	}

	@Test
	void r1617TargetPreflightChecksPinnedTargets() {
		DmnCompiledModel model = compile(POLICY_V1);
		DmnTargetPreflight.PreflightReport rustRep = DmnTargetPreflight.check(model, "rust");
		assertThat(rustRep.compatible()).isTrue();
		assertThat(rustRep.warnings()).isEmpty();
	}

	@Test
	void r1618PrReviewCardEvidenceReportReplayBundleAndCiGate(@TempDir Path dir) throws Exception {
		Path v1 = Files.writeString(dir.resolve("v1.decision"), POLICY_V1, StandardCharsets.UTF_8);
		Path v2 = Files.writeString(dir.resolve("v2.decision"), POLICY_V2, StandardCharsets.UTF_8);
		Path fixture = Files.writeString(dir.resolve("cases.fixture.json"), """
				{
				  "schemaVersion": "fixture/v1",
				  "cases": [
				    { "id": "small", "inputs": { "Amount": 5000, "CustomerTier": "STANDARD" } },
				    { "id": "threshold", "inputs": { "Amount": 15000, "CustomerTier": "STANDARD" } }
				  ]
				}
				""", StandardCharsets.UTF_8);
		Path evidence = dir.resolve("out/.dmn-evidence.json");
		Path bundle = dir.resolve("out/replay-bundle.json");

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		int rc = new DmnDslCli(new PrintStream(out, true, StandardCharsets.UTF_8),
				new PrintStream(err, true, StandardCharsets.UTF_8))
				.run(new String[]{"diff", v1.toString(), v2.toString(), "--dataset", fixture.toString(), "--format",
						"pr-md", "--evidence", evidence.toString(), "--bundle-out", bundle.toString(),
						"--fail-on-output-change"});

		// Gate fails (exit 1) because output changed on case "threshold"
		assertThat(rc).isEqualTo(DmnDslCli.EXIT_FAILURE);
		String md = out.toString(StandardCharsets.UTF_8);
		assertThat(md).contains("## Decision Policy Change Review").contains("| Output changed | **1** |")
				.contains("`threshold`").contains("`MANUAL_REVIEW` -> `AUTO_APPROVE`");

		assertThat(evidence).isRegularFile();
		String evJson = Files.readString(evidence, StandardCharsets.UTF_8);
		assertThat(evJson).contains("\"schemaVersion\":\"dmn.evidence/1\"").contains("\"gatePassed\":false")
				.contains("\"outputChangedCases\":1");

		assertThat(bundle).isRegularFile();
		DmnReplayBundle.VerificationResult verified = DmnReplayBundle
				.verify(Files.readString(bundle, StandardCharsets.UTF_8));
		assertThat(verified.reproduced()).as(verified.message()).isTrue();
		assertThat(verified.replayedReport().outputChangedCases()).isEqualTo(1);
	}

	@Test
	void r1619PayloadSanitizerRedactsPiiFlagsFloatPrecisionAndDropsUnknownInputs(@TempDir Path dir) throws Exception {
		Path modelFile = Files.writeString(dir.resolve("v1.decision"), POLICY_V1, StandardCharsets.UTF_8);
		Path payloadFile = Files.writeString(dir.resolve("prod.json"), """
				{
				  "Amount": 99999999999999999.12345,
				  "CustomerTier": "alice@example.com",
				  "customerEmail": "alice@example.com",
				  "iban": "DE89370400440532013000"
				}
				""", StandardCharsets.UTF_8);
		Path outFixture = dir.resolve("sanitized.fixture.json");

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		int rc = new DmnDslCli(new PrintStream(out, true, StandardCharsets.UTF_8),
				new PrintStream(err, true, StandardCharsets.UTF_8))
				.run(new String[]{"sanitize", payloadFile.toString(), "--model", modelFile.toString(), "--out",
						outFixture.toString(), "--format", "json"});
		assertThat(rc).isEqualTo(DmnDslCli.EXIT_OK);
		String json = out.toString(StandardCharsets.UTF_8);
		assertThat(json).contains("\"[REDACTED_EMAIL]\"").contains("exceeds IEEE-754 binary64 precision")
				.contains("\"customerEmail\"").contains("\"iban\"");

		// Resulting sanitized file must load cleanly via strict DmnFixtureLoader!
		DmnFixture loaded = DmnFixtureLoader.load(outFixture);
		assertThat(loaded.cases()).hasSize(1);
		assertThat(loaded.cases().getFirst().inputs().get("CustomerTier")).isEqualTo("[REDACTED_EMAIL]");
		assertThat(loaded.cases().getFirst().inputs()).doesNotContainKeys("customerEmail", "iban");
	}

	@Test
	void r1620TargetedSynthesizerAndHitPolicyOverlapExplainer() {
		DmnSource src = new DmnSource(DmnSourceId.of("memory:/limit.decision"),
				POLICY_V1.getBytes(StandardCharsets.UTF_8));
		DmnModelResolver empty = new InMemoryDmnModelResolver(List.of());

		DmnTargetedSynthesizer.TargetResult confirmed = DmnTargetedSynthesizer.synthesizeTarget(src, empty,
				"ApprovalAction", 0, "AUTO_APPROVE");
		assertThat(confirmed.status()).isEqualTo(DmnTargetedSynthesizer.SynthesisStatus.RUNTIME_CONFIRMED);
		assertThat(confirmed.witness()).isNotNull();

		DmnTargetedSynthesizer.TargetResult missed = DmnTargetedSynthesizer.synthesizeTarget(src, empty,
				"ApprovalAction", null, "IMPOSSIBLE_ACTION");
		assertThat(missed.status()).isEqualTo(DmnTargetedSynthesizer.SynthesisStatus.NOT_FOUND_WITHIN_BUDGET);

		// Rule 0 (<= 10000 & STANDARD) overlaps Rule 1 (<= 50000 & -) under FIRST!
		List<DmnTargetedSynthesizer.OverlapExplanation> overlaps = DmnTargetedSynthesizer.explainOverlaps(src, empty);
		assertThat(overlaps).isNotEmpty();
		assertThat(overlaps.getFirst().hitPolicy()).isEqualTo("FIRST");
		assertThat(overlaps.getFirst().matchedRuleIds()).contains(0, 1);
		assertThat(overlaps.getFirst().explanation()).contains("FIRST").contains("UNIQUE");
	}
}
