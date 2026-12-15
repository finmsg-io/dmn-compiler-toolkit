package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.cli.DmnDslCli;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Project scaffolding ({@code dmnc init}) and environment health diagnostics
 * ({@code dmnc doctor}) ({@code R16-21}).
 */
public final class DmnProjectScaffolder {

	public record InitResult(Path rootDir, List<String> createdFiles) {
	}

	public record DoctorCheck(String name, boolean ok, String detail) {
	}

	public record DoctorReport(boolean ok, String cliVersion, String javaVersion, List<DoctorCheck> checks) {
	}

	private DmnProjectScaffolder() {
	}

	public static InitResult init(Path targetDir, String projectName) throws IOException {
		Objects.requireNonNull(targetDir, "targetDir");
		String safeName = (projectName == null || projectName.isBlank()) ? "DecisionPolicy" : projectName.trim();
		Files.createDirectories(targetDir.resolve("model"));
		Files.createDirectories(targetDir.resolve("fixtures"));

		String v1 = """
				model "%s"
				namespace "urn:finmsg:%s:v1"
				id "%s_v1"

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

				test "Small standard auto-approves" {
				  given Amount = 5000
				  given CustomerTier = "STANDARD"
				  expect ApprovalAction = "AUTO_APPROVE"
				}
				""".formatted(safeName, safeName.toLowerCase(Locale.ROOT), safeName.toLowerCase(Locale.ROOT));

		String v2 = v1.replace(":v1", ":v2").replace("_v1", "_v2").replace("<= 10000", "<= 20000");

		String fixture = """
				{
				  "schemaVersion": "fixture/v1",
				  "description": "Starter regression fixture for %s",
				  "model": "model/policy-v1.decision",
				  "cases": [
				    {
				      "id": "standard-small",
				      "inputs": { "Amount": 5000, "CustomerTier": "STANDARD" },
				      "expected": { "ApprovalAction": "AUTO_APPROVE" }
				    },
				    {
				      "id": "standard-threshold",
				      "inputs": { "Amount": 15000, "CustomerTier": "STANDARD" },
				      "expected": { "ApprovalAction": "MANUAL_REVIEW" }
				    }
				  ]
				}
				""".formatted(safeName);

		String buildProfile = """
				{
				  "schemaVersion": "build-profile/v1",
				  "toolkitVersion": "%s",
				  "source": "model/policy-v1.decision",
				  "target": "dmnir",
				  "out": "build/policy-v1.dmnir",
				  "preflight": true,
				  "strict": true
				}
				""".formatted(DmnDslCli.CLI_VERSION);

		String readme = """
				# %s (FinMsg DMN Toolkit %s)

				```bash
				dmnc doctor .
				dmnc check model/policy-v1.decision --strict
				dmnc test model/policy-v1.decision
				dmnc diff model/policy-v1.decision model/policy-v2.decision --dataset fixtures/cases.fixture.json
				dmnc build --profile dmn-build.json
				```
				""".formatted(safeName, DmnDslCli.CLI_VERSION);

		List<String> created = new ArrayList<>();
		writeIfAbsent(targetDir, "model/policy-v1.decision", v1, created);
		writeIfAbsent(targetDir, "model/policy-v2.decision", v2, created);
		writeIfAbsent(targetDir, "fixtures/cases.fixture.json", fixture, created);
		writeIfAbsent(targetDir, "dmn-build.json", buildProfile, created);
		writeIfAbsent(targetDir, "README.md", readme, created);
		return new InitResult(targetDir.toAbsolutePath().normalize(), List.copyOf(created));
	}

	public static DoctorReport doctor(Path workspaceDir) {
		List<DoctorCheck> checks = new ArrayList<>();
		String javaVer = System.getProperty("java.version", "unknown");
		int major = Runtime.version().feature();
		checks.add(new DoctorCheck("java-runtime", major >= 25,
				"Java " + javaVer + " (feature=" + major + ", required >= 25)"));
		checks.add(new DoctorCheck("cli-version", true, "dmnc " + DmnDslCli.CLI_VERSION));

		Path dir = workspaceDir == null
				? Path.of(".").toAbsolutePath().normalize()
				: workspaceDir.toAbsolutePath().normalize();
		boolean dirExists = Files.isDirectory(dir);
		checks.add(new DoctorCheck("workspace-dir", dirExists,
				dirExists ? "Workspace directory exists: " + dir : "Workspace directory not found: " + dir));

		Path profile = dir.resolve("dmn-build.json");
		if (Files.isRegularFile(profile)) {
			try {
				DmnBuildProfile.Profile parsed = DmnBuildProfile.load(profile);
				checks.add(new DoctorCheck("build-profile", true,
						"Valid build-profile/v1 (source=" + parsed.source() + ", target=" + parsed.target() + ")"));
			} catch (Exception ex) {
				checks.add(new DoctorCheck("build-profile", false, "Invalid dmn-build.json: " + ex.getMessage()));
			}
		} else {
			checks.add(new DoctorCheck("build-profile", true,
					"No dmn-build.json present (optional; run 'dmnc init' to create one)"));
		}

		boolean allOk = checks.stream().allMatch(DoctorCheck::ok);
		return new DoctorReport(allOk, DmnDslCli.CLI_VERSION, javaVer, List.copyOf(checks));
	}

	private static void writeIfAbsent(Path root, String rel, String content, List<String> created) throws IOException {
		Path p = root.resolve(rel);
		if (!Files.exists(p)) {
			Files.writeString(p, content, StandardCharsets.UTF_8);
			created.add(rel);
		}
	}
}
