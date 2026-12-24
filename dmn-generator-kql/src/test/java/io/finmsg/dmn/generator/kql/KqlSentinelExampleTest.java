package io.finmsg.dmn.generator.kql;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.fixture.DmnTargetPreflight;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * CI-verified test ensuring {@code examples/kql-sentinel-enrichment/} stays
 * compilable, preflight-clean, and emits valid tabular and stored-function KQL.
 */
class KqlSentinelExampleTest {

	@Test
	void sentinelAlertTriageExampleCompilesAndGeneratesValidKql() throws Exception {
		Path examplePath = Path.of("..", "examples", "kql-sentinel-enrichment", "sentinel-alert-triage.decision")
				.toAbsolutePath().normalize();
		if (!Files.exists(examplePath)) {
			examplePath = Path.of("examples", "kql-sentinel-enrichment", "sentinel-alert-triage.decision")
					.toAbsolutePath().normalize();
		}
		assertThat(examplePath).exists();

		DmnSource src = new DmnSource(DmnSourceId.of(examplePath.toUri().toString()), Files.readAllBytes(examplePath));
		DmnCompilationResult comp = new DmnCompiler().compile(src, new InMemoryDmnModelResolver(List.of()),
				DmnCompilerOptions.optimized());
		assertThat(comp.isSuccess()).as("Diagnostics: %s", comp.diagnostics()).isTrue();

		DmnCompiledModel compiled = comp.compiledModel().orElseThrow();
		DmnTargetPreflight.PreflightReport preflight = DmnTargetPreflight.check(compiled, "kql");
		assertThat(preflight.compatible()).isTrue();
		assertThat(preflight.warnings()).isEmpty();

		Map<Integer, String> slotNames = new LinkedHashMap<>();
		compiled.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
		compiled.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

		DmnKqlGeneratorOptions opts = DmnKqlGeneratorOptions.tabularQuery("SigninLogs", slotNames)
				.withPassthroughColumns(List.of("UserPrincipalName", "IPAddress"))
				.withMetadata(compiled.modelName(), compiled.namespace(), null);
		DmnKqlGeneratorResult res = new DmnKqlGenerator().generate(compiled.optimizedModel(), opts);

		assertThat(res.tabularQuery()).contains("SigninLogs").contains("| extend RiskScore = ")
				.contains("| extend Severity = case(").contains("| extend EscalateToSoc = ")
				.contains("| project UserPrincipalName, IPAddress, RiskScore, Severity, EscalateToSoc")
				.doesNotContain("real(");

		assertThat(res.storedFunctionDdl()).contains(".create-or-alter function with (folder=\"dmn\"")
				.contains("sentinel_alert_triage(T:(").contains("FailedLogins:decimal")
				.contains("ImpossibleTravel:bool");
	}
}
