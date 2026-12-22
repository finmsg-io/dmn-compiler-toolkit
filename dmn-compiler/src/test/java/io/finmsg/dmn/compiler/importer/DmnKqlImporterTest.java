package io.finmsg.dmn.compiler.importer;

import static org.junit.jupiter.api.Assertions.*;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.cli.DmnDslCli;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies {@link DmnKqlImporter} and {@code dmnc import --from kql}
 * ({@code IDEA-029} MVP): Sentinel case/in/between lifting, nested iff
 * flattening, stateful summarize boundary split, and end-to-end compilation +
 * evaluation.
 */
class DmnKqlImporterTest {

	@Test
	void liftsSentinelCaseInBetweenAndWhereIntoCompilingExecutableModel() {
		String kql = """
				let HighLimit = 50000;
				datatable(Amount: decimal, Country: string, Velocity24h: decimal)
				| extend RiskTier = case(
				    Amount > HighLimit and Country in ("KP", "IR", "SY"), "CRITICAL",
				    Velocity24h between (10 .. 50), "HIGH",
				    Amount <= 1000, "LOW",
				    "MEDIUM"
				)
				| where RiskTier in ("CRITICAL", "HIGH")
				""";

		DmnKqlImporter.ImportResult res = DmnKqlImporter.importKql(kql, "SentinelPaymentTriage");
		assertTrue(res.ok(), "Expected successful KQL import: " + res.diagnostics());
		assertEquals("SentinelPaymentTriage", res.modelName());
		assertTrue(res.dsl().contains("table first"), res.dsl());
		assertTrue(res.dsl().contains("decision RiskTier: string"), res.dsl());
		assertTrue(res.dsl().contains("decision AlertTriggered: boolean"), res.dsl());

		// Must compile cleanly with zero errors and evaluate accurately
		DmnSource src = new DmnSource(DmnSourceId.of("urn:test:sentinel.decision"),
				res.dsl().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult comp = new DmnCompiler().compile(src);
		assertTrue(comp.isSuccess(), "Lifted .decision failed to compile: " + comp.diagnostics() + "\n" + res.dsl());

		DmnCompiledModel model = comp.compiledModel().orElseThrow();
		assertEquals("CRITICAL", model.evaluateDecision("RiskTier",
				Map.of("Amount", new BigDecimal("75000"), "Country", "KP", "Velocity24h", BigDecimal.ONE)));
		assertEquals(Boolean.TRUE, model.evaluateDecision("AlertTriggered",
				Map.of("Amount", new BigDecimal("75000"), "Country", "KP", "Velocity24h", BigDecimal.ONE)));
		assertEquals("HIGH", model.evaluateDecision("RiskTier",
				Map.of("Amount", new BigDecimal("2000"), "Country", "US", "Velocity24h", BigDecimal.valueOf(25))));
		assertEquals("LOW", model.evaluateDecision("RiskTier",
				Map.of("Amount", new BigDecimal("500"), "Country", "US", "Velocity24h", BigDecimal.ONE)));
		assertEquals(Boolean.FALSE, model.evaluateDecision("AlertTriggered",
				Map.of("Amount", new BigDecimal("500"), "Country", "US", "Velocity24h", BigDecimal.ONE)));
	}

	@Test
	void splitsStatefulSummarizeIntoUpstreamFeaturePrepWithDiagnostic(@TempDir Path tmp) throws Exception {
		String kql = """
				SecurityEvent
				| summarize FailedLogins = count() by Account, bin(TimeGenerated, 1h)
				| extend Severity = iff(FailedLogins >= 20, "HIGH", iff(FailedLogins >= 5, "MEDIUM", "LOW"))
				""";

		Path kqlFile = tmp.resolve("login-triage.kql");
		Path outFile = tmp.resolve("login-triage.decision");
		Files.writeString(kqlFile, kql, StandardCharsets.UTF_8);

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		int rc = new DmnDslCli(new PrintStream(out, true, StandardCharsets.UTF_8),
				new PrintStream(err, true, StandardCharsets.UTF_8))
				.run(new String[]{"import", kqlFile.toString(), "--from", "kql", "--out", outFile.toString(),
						"--verify-cpsat", "--format", "json"});
		assertEquals(0, rc, err.toString(StandardCharsets.UTF_8));
		String json = out.toString(StandardCharsets.UTF_8);
		assertTrue(json.contains("\"ok\":true"), json);
		assertTrue(json.contains("\"cpsatAudit\""), json);
		assertTrue(json.contains("summarize"), json);
		assertTrue(Files.isRegularFile(outFile));

		String dsl = Files.readString(outFile, StandardCharsets.UTF_8);
		DmnSource src = new DmnSource(DmnSourceId.of(outFile.toUri().toString()), dsl.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult comp = new DmnCompiler().compile(src);
		assertTrue(comp.isSuccess(), "Lifted iff chain failed to compile: " + comp.diagnostics() + "\n" + dsl);
		DmnCompiledModel model = comp.compiledModel().orElseThrow();
		assertEquals("HIGH", model.evaluateDecision("Severity", Map.of("FailedLogins", BigDecimal.valueOf(25))));
		assertEquals("MEDIUM", model.evaluateDecision("Severity", Map.of("FailedLogins", BigDecimal.valueOf(7))));
		assertEquals("LOW", model.evaluateDecision("Severity", Map.of("FailedLogins", BigDecimal.ONE)));
	}
}
