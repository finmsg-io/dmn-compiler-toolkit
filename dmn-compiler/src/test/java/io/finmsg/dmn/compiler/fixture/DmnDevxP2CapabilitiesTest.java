package io.finmsg.dmn.compiler.fixture;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.cli.DmnDslCli;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end tests for {@code IDEA-027} {@code P2} capabilities
 * ({@code R16-21}..{@code R16-22}): {@code dmnc init}, {@code dmnc doctor},
 * {@code dmnc lint}, {@code dmnc build --profile},
 * {@code dmnc test --affected}, and {@code dmnc watch --once}.
 */
class DmnDevxP2CapabilitiesTest {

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
	void r1621InitDoctorBuildAndWatchWorkEndToEnd(@TempDir Path dir) {
		Path projectDir = dir.resolve("my-policy");

		// 1. dmnc init
		CliResult initRes = invoke("init", projectDir.toString(), "--name", "PaymentGate", "--format", "json");
		assertThat(initRes.exitCode()).isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(initRes.stdout()).contains("\"command\":\"init\"").contains("dmn-build.json");
		assertThat(projectDir.resolve("model/policy-v1.decision")).isRegularFile();
		assertThat(projectDir.resolve("fixtures/cases.fixture.json")).isRegularFile();

		// 2. dmnc doctor
		CliResult docRes = invoke("doctor", projectDir.toString(), "--format", "json");
		assertThat(docRes.exitCode()).isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(docRes.stdout()).contains("\"ok\":true").contains("java-runtime").contains("build-profile");

		// 3. Generated project passes check, test, diff, build --profile, and watch
		// --once
		Path v1 = projectDir.resolve("model/policy-v1.decision");
		Path v2 = projectDir.resolve("model/policy-v2.decision");
		Path fixture = projectDir.resolve("fixtures/cases.fixture.json");
		Path profile = projectDir.resolve("dmn-build.json");

		assertThat(invoke("check", v1.toString(), "--strict").exitCode()).isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(invoke("test", v1.toString()).exitCode()).isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(invoke("diff", v1.toString(), v2.toString(), "--dataset", fixture.toString()).exitCode())
				.isEqualTo(DmnDslCli.EXIT_OK);

		CliResult buildRes = invoke("build", "--profile", profile.toString(), "--format", "json");
		assertThat(buildRes.exitCode()).isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(buildRes.stdout()).contains("\"ok\":true").contains("\"target\":\"dmnir\"").contains("sha256:");
		assertThat(projectDir.resolve("build/policy-v1.dmnir")).isRegularFile();

		CliResult watchRes = invoke("watch", v1.toString(), "--once", "--format", "json");
		assertThat(watchRes.exitCode()).isEqualTo(DmnDslCli.EXIT_OK);
	}

	@Test
	void r1622ModelLinterSeparatesProvenFindingsFromHeuristics(@TempDir Path dir) throws Exception {
		String messy = """
				model "Messy"
				namespace "urn:p2:messy"

				input X: number

				decision Tier: string
				  requires X
				  table first {
				    when X: number => result: string
				    | - | => "CATCHALL"
				    | > 10 | => "SHADOWED"
				    | > 10 | => "DUPLICATE"
				  }
				""";
		Path file = Files.writeString(dir.resolve("messy.decision"), messy, StandardCharsets.UTF_8);

		CliResult lint = invoke("lint", file.toString(), "--format", "json");
		assertThat(lint.exitCode()).isEqualTo(DmnDslCli.EXIT_FAILURE);
		assertThat(lint.stdout()).contains("\"category\":\"PROVEN\"").contains("LINT_SHADOWED_BY_CATCHALL")
				.contains("LINT_DUPLICATE_PREDICATE").contains("\"category\":\"HEURISTIC\"")
				.contains("LINT_UNTESTED_MODEL");
	}

	@Test
	void r1622AffectedTestSelectorAndConservativeFallback(@TempDir Path dir) throws Exception {
		String dsl = """
				model "Multi"
				namespace "urn:p2:multi"

				input A: number
				input B: number

				decision D1: number
				  requires A
				  = A + 1

				decision D2: number
				  requires D1
				  = D1 * 2

				decision Independent: number
				  requires B
				  = B + 10

				test "Tests D2" {
				  given A = 5
				  given B = 1
				  expect D2 = 12
				}

				test "Tests Independent" {
				  given A = 5
				  given B = 1
				  expect Independent = 11
				}
				""";

		// Changing D1 transitively affects D2, NOT Independent
		DmnAffectedTestSelector.Selection sel = DmnAffectedTestSelector.select(dsl, Set.of("D1"));
		assertThat(sel.fallbackToFullRun()).isFalse();
		assertThat(sel.sourceDigest()).startsWith("sha256:");
		assertThat(sel.affectedDecisions()).containsExactlyInAnyOrder("D1", "D2");
		assertThat(sel.selectedTestNames()).containsExactly("Tests D2");

		// Changing an input triggers conservative full-run fallback
		DmnAffectedTestSelector.Selection fallback = DmnAffectedTestSelector.select(dsl, Set.of("A"));
		assertThat(fallback.fallbackToFullRun()).isTrue();
		assertThat(fallback.selectedTestNames()).containsExactlyInAnyOrder("Tests D2", "Tests Independent");

		// CLI dmnc test --affected D1 runs only 1 affected test
		Path file = Files.writeString(dir.resolve("multi.decision"), dsl, StandardCharsets.UTF_8);
		CliResult testRes = invoke("test", file.toString(), "--affected", "D1", "--format", "json");
		assertThat(testRes.exitCode()).isEqualTo(DmnDslCli.EXIT_OK);
		assertThat(testRes.stdout()).contains("\"total\":1").contains("\"Tests D2\"");
	}
}
