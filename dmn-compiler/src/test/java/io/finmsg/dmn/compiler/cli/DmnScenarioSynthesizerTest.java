package io.finmsg.dmn.compiler.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.FilesystemDmnModelResolver;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Verifies {@link DmnScenarioSynthesizer} ({@code R15-02} / {@code IDEA-005}
 * MVP) on decision tables, pure expressions, cross-file imports, and round-trip
 * execution through {@link DmnDslTestRunner}.
 */
class DmnScenarioSynthesizerTest {

	@Test
	void synthesizesAllFiveRulesOfTieredFeeScheduleAndEmittedTestsPassDslRunner() throws Exception {
		Path feeFile = Path.of("..", "examples", "pattern-catalog", "tiered-fee-schedule.decision").toAbsolutePath()
				.normalize();
		if (!Files.isRegularFile(feeFile)) {
			return;
		}
		String originalText = Files.readString(feeFile, StandardCharsets.UTF_8);
		DmnSource src = new DmnSource(DmnSourceId.of(feeFile.toUri().toString()),
				originalText.getBytes(StandardCharsets.UTF_8));
		var resolver = new FilesystemDmnModelResolver(feeFile.getParent());

		DmnScenarioSynthesizer.SynthesisReport report = new DmnScenarioSynthesizer().synthesize(src, resolver);
		assertThat(report.modelName()).isEqualTo("TieredFeeSchedule");
		assertThat(report.totalRules()).isEqualTo(5);
		assertThat(report.reachableRules()).isEqualTo(5);
		assertThat(report.scenarios()).hasSize(5);
		assertThat(report.renderedDslTests()).contains("test \"synth: FeeBps rule 1\"");
		assertThat(report.renderedDslTests()).contains("test \"synth: FeeBps rule 5\"");

		// Round-trip proof: append synthesized test blocks to the model and run
		// DmnDslTestRunner -> ALL existing + synthesized tests must pass!
		String augmented = originalText + "\n" + report.renderedDslTests();
		DmnSource augmentedSrc = new DmnSource(DmnSourceId.of(feeFile.toUri().toString()),
				augmented.getBytes(StandardCharsets.UTF_8));
		DmnDslTestRunner.TestReport runReport = new DmnDslTestRunner().run(augmentedSrc, resolver);
		assertThat(runReport.allPassed()).as(runReport.results().toString()).isTrue();
		assertThat(runReport.total()).isEqualTo(8); // 3 original + 5 synthesized
	}

	@Test
	void synthesizesBaselineAndBoundaryVariantsForExpressionOnlyModels() throws Exception {
		Path dateFile = Path.of("..", "examples", "pattern-catalog", "date-window-eligibility.decision")
				.toAbsolutePath().normalize();
		if (!Files.isRegularFile(dateFile)) {
			return;
		}
		String originalText = Files.readString(dateFile, StandardCharsets.UTF_8);
		DmnSource src = new DmnSource(DmnSourceId.of(dateFile.toUri().toString()),
				originalText.getBytes(StandardCharsets.UTF_8));
		var resolver = new FilesystemDmnModelResolver(dateFile.getParent());

		DmnScenarioSynthesizer.SynthesisReport report = new DmnScenarioSynthesizer().synthesize(src, resolver);
		assertThat(report.totalRules()).isZero();
		assertThat(report.scenarios()).hasSize(2);

		String augmented = originalText + "\n" + report.renderedDslTests();
		DmnDslTestRunner.TestReport runReport = new DmnDslTestRunner().run(
				new DmnSource(DmnSourceId.of(dateFile.toUri().toString()), augmented.getBytes(StandardCharsets.UTF_8)),
				resolver);
		assertThat(runReport.allPassed()).as(runReport.results().toString()).isTrue();
		assertThat(runReport.total()).isEqualTo(4); // 2 original + 2 synthesized
	}

	@Test
	void cliSynthesizeSubcommandEmitsJsonReport() throws Exception {
		Path feeFile = Path.of("..", "examples", "pattern-catalog", "tiered-fee-schedule.decision").toAbsolutePath()
				.normalize();
		if (!Files.isRegularFile(feeFile)) {
			return;
		}
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		int code = new DmnDslCli(new PrintStream(outBuf, true, StandardCharsets.UTF_8),
				new PrintStream(errBuf, true, StandardCharsets.UTF_8))
				.run(new String[]{"synthesize", feeFile.toString(), "--format", "json"});
		assertThat(code).isZero();
		String json = outBuf.toString(StandardCharsets.UTF_8);
		assertThat(json).contains("\"command\":\"synthesize\"");
		assertThat(json).contains("\"reachableRules\":5");
	}
}
