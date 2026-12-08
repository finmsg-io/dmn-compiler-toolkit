package io.finmsg.dmn.compiler.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DmnDslCliR15Test {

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
	void supportsVersionHelpFormatCheckInspectAndFlexibleFlags(@TempDir Path tempDir) throws Exception {
		// --version
		CliResult ver = invoke("--version", "--format=json");
		assertThat(ver.exitCode()).isEqualTo(0);
		assertThat(ver.stdout()).contains("\"version\":\"" + DmnDslCli.CLI_VERSION + "\"");

		// Per-subcommand --help
		CliResult help = invoke("check", "--help");
		assertThat(help.exitCode()).isEqualTo(0);
		assertThat(help.stdout()).contains("Usage: dmnc").contains("synthesize").contains("inspect");

		Path model = tempDir.resolve("sample.decision");
		Files.writeString(model,
				"model Sample\nnamespace \"urn:cli:sample\"\ninput X: number\ndecision Y: number\n  requires X\n  = X + 1\n",
				StandardCharsets.UTF_8);

		// format --check detects unformatted file (exit 1), --write formats it, then
		// --check passes (exit 0)
		CliResult fmtCheck1 = invoke("format", model.toString(), "--check", "--format=json");
		assertThat(fmtCheck1.exitCode()).isEqualTo(1);
		assertThat(fmtCheck1.stdout()).contains("\"changed\":true");

		CliResult fmtWrite = invoke("format", model.toString(), "--write", "--format=json");
		assertThat(fmtWrite.exitCode()).isEqualTo(0);
		assertThat(fmtWrite.stdout()).contains("\"changed\":true");

		CliResult fmtCheck2 = invoke("format", model.toString(), "--check", "--format=json");
		assertThat(fmtCheck2.exitCode()).isEqualTo(0);
		assertThat(fmtCheck2.stdout()).contains("\"changed\":false");

		// inspect .decision
		CliResult inspModel = invoke("inspect", model.toString(), "--format=json");
		assertThat(inspModel.exitCode()).isEqualTo(0);
		assertThat(inspModel.stdout()).contains("\"kind\":\"model\"").contains("\"modelName\":\"Sample\"")
				.contains("\"X\":\"NUMBER\"").contains("\"Y\":\"NUMBER\"");

		// compile + inspect .dmnir + export with --dmn-version before --out
		Path dmnir = tempDir.resolve("sample.dmnir");
		CliResult comp = invoke("compile", "--out=" + dmnir, model.toString(), "--format=json");
		assertThat(comp.exitCode()).isEqualTo(0);
		assertThat(dmnir).isRegularFile();

		CliResult inspIr = invoke("inspect", dmnir.toString(), "--format=json");
		assertThat(inspIr.exitCode()).isEqualTo(0);
		assertThat(inspIr.stdout()).contains("\"kind\":\"dmnir\"").contains("\"wireVersion\":\"1.0\"")
				.contains("sha256:");

		Path xmlDir = tempDir.resolve("xml");
		CliResult exp = invoke("export", model.toString(), "--dmn-version=1.6", "--out", xmlDir.toString(),
				"--format=json");
		assertThat(exp.exitCode()).isEqualTo(0);
		assertThat(exp.stdout()).contains("\"dmnVersion\":\"DMN_1_6\"");
	}
}
