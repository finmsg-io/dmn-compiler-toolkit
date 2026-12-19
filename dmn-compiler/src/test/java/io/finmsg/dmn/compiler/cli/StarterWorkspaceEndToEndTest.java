package io.finmsg.dmn.compiler.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * CI-verified end-to-end test for the minimal starter workspace
 * ({@code examples/starter-workspace}) and hardened CLI fixture/exit-code
 * contracts ({@code R16-13}).
 */
class StarterWorkspaceEndToEndTest {

	private static Path starterDir() {
		Path direct = Path.of("examples/starter-workspace");
		if (Files.isDirectory(direct)) {
			return direct;
		}
		return Path.of("../examples/starter-workspace");
	}

	private record CliResult(int exitCode, String stdout, String stderr) {
	}

	private static CliResult invoke(String... args) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		int code = new DmnDslCli(new PrintStream(out, true, StandardCharsets.UTF_8),
				new PrintStream(err, true, StandardCharsets.UTF_8)).run(args);
		return new CliResult(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
	}

	@Test
	void starterWorkspaceRunsCheckTestEvalDiffAndCompileCleanly(@TempDir Path tempDir) {
		Path dir = starterDir();
		Path v1 = dir.resolve("policy-v1.decision");
		Path v2 = dir.resolve("policy-v2.decision");
		Path fixture = dir.resolve("fixtures/cases.fixture.json");

		assertThat(invoke("check", v1.toString(), "--strict", "--format", "json").exitCode())
				.isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(invoke("test", v1.toString(), "--format", "json").exitCode()).isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(invoke("check", v2.toString(), "--strict", "--format", "json").exitCode())
				.isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(invoke("test", v2.toString(), "--format", "json").exitCode()).isEqualTo(DmnDslCli.EXIT_OK);

		CliResult eval = invoke("eval", v1.toString(), "--input", "{\"Amount\":15000,\"CustomerTier\":\"STANDARD\"}",
				"--trace", "--format", "json");
		assertThat(eval.exitCode()).isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(eval.stdout()).contains("\"ApprovalAction\":\"MANUAL_REVIEW\"").contains("\"selectedRuleIds\":[3]");

		CliResult diff = invoke("diff", v1.toString(), v2.toString(), "--dataset", fixture.toString(), "--format",
				"json");
		assertThat(diff.exitCode()).isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(diff.stdout()).contains("\"outcomeSchema\":\"dmn.outcome/1\"").contains("\"outcome\":\"OK\"")
				.contains("\"fixtureSchema\":\"fixture/v1\"").contains("\"totalCases\":3")
				.contains("\"outputChangedCases\":1").contains("\"unchangedCases\":2")
				.contains("\"standard-threshold-change\"");

		Path outIr = tempDir.resolve("starter-v2.dmnir");
		CliResult comp = invoke("compile", v2.toString(), "--out", outIr.toString(), "--format", "json");
		assertThat(comp.exitCode()).isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(outIr).isRegularFile();
	}

	@Test
	void diffRejectsMalformedFixtureWithExitCode3FileRecordFieldAndNextStep(@TempDir Path tempDir) throws Exception {
		Path dir = starterDir();
		Path badFixture = tempDir.resolve("missing-inputs.fixture.json");
		Files.writeString(badFixture, """
				{
				  "schemaVersion": "fixture/v1",
				  "cases": [
				    { "id": "ok-case", "inputs": { "Amount": 100, "CustomerTier": "STANDARD" } },
				    { "id": "broken-case" }
				  ]
				}
				""", StandardCharsets.UTF_8);

		CliResult diff = invoke("diff", dir.resolve("policy-v1.decision").toString(),
				dir.resolve("policy-v2.decision").toString(), "--dataset", badFixture.toString(), "--format", "json");
		assertThat(diff.exitCode()).isEqualTo(DmnDslCli.EXIT_USAGE);
		assertThat(diff.stdout()).contains("\"exitCode\":3").contains("\"outcome\":\"MALFORMED_FIXTURE_OR_USAGE\"")
				.contains("\"recordIndex\":1").contains("\"fieldPath\":\"$.cases[1].inputs\"")
				.contains("\"nextStep\":");
	}
}
