package io.finmsg.dmn.compiler;

import static org.junit.jupiter.api.Assertions.*;

import io.finmsg.dmn.compiler.cli.DmnDslTestRunner;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher;
import io.finmsg.dmn.compiler.fixture.DmnLoadGenerator;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * CI smoke test ensuring the flagship ISO 20022 sanctions triage showcase
 * ({@code examples/sanctions-triage/sanctions-triage.decision},
 * {@code IDEA-019}) always compiles, passes all inline tests, supports
 * counterfactual explanation, and generates deterministic load fixtures.
 */
class SanctionsTriageShowcaseTest {

	@Test
	void sanctionsTriageShowcaseCompilesPassesTestsExplainsAndGeneratesLoad(@TempDir Path tmp) throws Exception {
		Path modelPath = locateShowcaseFile();
		DmnSource src = new DmnSource(DmnSourceId.of(modelPath.toUri().toString()), Files.readAllBytes(modelPath));
		DmnModelResolver resolver = new FilesystemDmnModelResolver(modelPath.getParent());

		// 1. Compile cleanly
		DmnCompilationResult comp = new DmnCompiler().compile(src, resolver, DmnCompilerOptions.optimized());
		assertTrue(comp.isSuccess(), "Showcase compile failed: " + comp.diagnostics());

		// 2. Run all inline .decision test blocks
		DmnDslTestRunner.TestReport report = new DmnDslTestRunner().run(src, resolver);
		assertTrue(report.allPassed(), "Inline showcase tests failed: " + report.results());
		assertEquals(5, report.results().size());

		// 3. Counterfactual explanation (why not STP_RELEASE?)
		Map<String, Object> escalated = Map.of("NameMatchScore", BigDecimal.valueOf(90), "CorridorCountry", "DE",
				"SettlementAmountUsd", BigDecimal.valueOf(75000), "IsPoliticallyExposed", Boolean.FALSE,
				"WatchlistRegime", "EU_CFSP");
		DmnCounterfactualSearcher.CounterfactualResult cf = DmnCounterfactualSearcher.search(src, resolver, escalated,
				"ComplianceAction", "STP_RELEASE", Set.of("CorridorCountry", "IsPoliticallyExposed"), 256, "heuristic");
		assertEquals(DmnCounterfactualSearcher.Status.COUNTERFACTUAL_FOUND, cf.status(), cf.explanation());

		// 4. Deterministic load generation
		Path out = tmp.resolve("sanctions-load.jsonl");
		DmnLoadGenerator.LoadGenResult load = DmnLoadGenerator.generate(comp.compiledModel().orElseThrow(), "duckdb",
				"boundary", 500L, 42L, out);
		assertEquals(500L, load.rows());
		assertTrue(Files.size(out) > 0);
	}

	private static Path locateShowcaseFile() {
		Path p = Path.of("examples/sanctions-triage/sanctions-triage.decision");
		if (Files.isRegularFile(p)) {
			return p.toAbsolutePath().normalize();
		}
		Path parent = Path.of("../examples/sanctions-triage/sanctions-triage.decision");
		assertTrue(Files.isRegularFile(parent), "Could not locate examples/sanctions-triage/sanctions-triage.decision");
		return parent.toAbsolutePath().normalize();
	}
}
