package io.finmsg.dmn.compiler;

import static org.junit.jupiter.api.Assertions.*;

import io.finmsg.dmn.compiler.cli.DmnDslTestRunner;
import io.finmsg.dmn.compiler.cli.DmnScenarioSynthesizer;
import io.finmsg.dmn.compiler.dmnir.DmnIrRuntimeAdapter;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarDmnExporter;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarProducer;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import io.finmsg.dmn.dmnir.codec.DmnIrCanonicalizer;
import io.finmsg.dmn.frontend.dsl.DmnDslFormatter;
import io.finmsg.dmn.frontend.dsl.DmnDslReader;
import io.finmsg.dmn.frontend.xml.dmn.DmnVersion;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * End-to-end verification of the elaborated Release 1.5.0 Composable Pattern
 * Catalog ({@code examples/pattern-catalog/}) and Java library usage workflows
 * ({@code examples/library-usage/}).
 */
class PatternCatalogAndLibraryExamplesTest {

	private static Path catalogDir() {
		Path candidate = Path.of("examples", "pattern-catalog");
		if (Files.isDirectory(candidate)) {
			return candidate;
		}
		return Path.of("..", "examples", "pattern-catalog").normalize();
	}

	@Test
	void allPatternCatalogModelsFormatIdempotentlyAndPassInlineTests() throws Exception {
		Path dir = catalogDir();
		DmnDslReader reader = new DmnDslReader();
		FilesystemDmnModelResolver resolver = new FilesystemDmnModelResolver(dir);
		DmnDslTestRunner testRunner = new DmnDslTestRunner();

		List<String> allFiles = List.of("common-thresholds.decision", "iso-validation-lib.decision",
				"tiered-fee-schedule.decision", "date-window-eligibility.decision", "payment-routing-and-fees.decision",
				"credit-risk-scoring.decision", "sla-escalation-matrix.decision");

		for (String name : allFiles) {
			Path file = dir.resolve(name);
			assertTrue(Files.isRegularFile(file), "Missing pattern file: " + file);
			String src = Files.readString(file, StandardCharsets.UTF_8);
			String fmt1 = DmnDslFormatter.format(reader.parse(src));
			String fmt2 = DmnDslFormatter.format(reader.parse(fmt1));
			assertEquals(fmt1, fmt2, "Formatter must be idempotent on " + name);
		}

		Map<String, Integer> expectedTestCounts = Map.of("tiered-fee-schedule.decision", 3,
				"date-window-eligibility.decision", 2, "payment-routing-and-fees.decision", 5,
				"credit-risk-scoring.decision", 4, "sla-escalation-matrix.decision", 3);

		for (var entry : expectedTestCounts.entrySet()) {
			Path file = dir.resolve(entry.getKey());
			DmnSource source = new DmnSource(DmnSourceId.of(file.toUri().toString()), Files.readAllBytes(file));
			DmnDslTestRunner.TestReport report = testRunner.run(source, resolver);
			assertEquals(entry.getValue(), report.results().size(), "Unexpected test count for " + entry.getKey());
			assertTrue(report.allPassed(), "Inline tests failed for " + entry.getKey() + ": " + report.results());
		}
	}

	@Test
	void multiFilePaymentRoutingEvaluatesDirectlyAndRoundTripsThroughDmnIrV1AndDmn16Xml() throws Exception {
		Path dir = catalogDir();
		Path modelPath = dir.resolve("payment-routing-and-fees.decision");
		DmnSource rootSource = new DmnSource(DmnSourceId.of(modelPath.toUri().toString()),
				Files.readAllBytes(modelPath));
		FilesystemDmnModelResolver resolver = new FilesystemDmnModelResolver(dir);

		// 1. Direct compilation & evaluation
		DmnCompiler compiler = new DmnCompiler();
		DmnCompilationResult direct = compiler.compile(rootSource, resolver, DmnCompilerOptions.optimized());
		assertFalse(direct.hasErrors(), "Direct compilation errors: " + direct.diagnostics());

		Map<String, Object> corporateWire = Map.of("Order",
				Map.of("Amount", new BigDecimal("200000"), "Currency", "USD", "Country", "US", "Segment", "CORPORATE"));
		var directModel = direct.compiledModel().orElseThrow();
		assertEquals("SWIFT_WIRE", directModel.evaluateDecision("RoutingChannel", corporateWire));
		assertEquals(0, new BigDecimal("300")
				.compareTo((BigDecimal) directModel.evaluateDecision("SettlementFee", corporateWire)));

		// 2. Portable DMNIR v1.0 production + canonical SHA-256
		var produced = new DmnIrScalarProducer().produce(rootSource, resolver);
		byte[] canonicalBytes = DmnIrCanonicalizer.canonicalBytes(produced.artifact());
		var verified = new DmnIrArtifactReader().read(canonicalBytes);
		assertEquals(1, verified.artifact().getSchemaVersion().getMajor());
		assertEquals(0, verified.artifact().getSchemaVersion().getMinor());
		String sha256 = DmnIrCanonicalizer.sha256(verified.artifact());
		assertTrue(sha256.startsWith("sha256:") && sha256.length() == 71);
		assertFalse(new DmnIrRuntimeAdapter().adapt(verified).runtimeModel().decisions().isEmpty());

		// 3. Artifact-only DMN 1.6 XML export & round-trip evaluation parity
		var exported = new DmnIrScalarDmnExporter().export(verified, DmnVersion.DMN_1_6);
		List<DmnSource> xmlSources = exported.documents().entrySet().stream()
				.map(entry -> new DmnSource(DmnSourceId.of("memory:/exported/" + entry.getKey()),
						entry.getValue().getBytes(StandardCharsets.UTF_8)))
				.toList();
		DmnSource xmlRoot = xmlSources.stream().filter(s -> s.id().uri().toString().endsWith(exported.rootDocument()))
				.findFirst().orElseThrow();
		DmnCompilationResult xmlCompiled = compiler.compile(xmlRoot, new InMemoryDmnModelResolver(xmlSources),
				DmnCompilerOptions.optimized());
		assertFalse(xmlCompiled.hasErrors(), "Exported DMN 1.6 XML errors: " + xmlCompiled.diagnostics());
		var xmlModel = xmlCompiled.compiledModel().orElseThrow();
		assertEquals(directModel.evaluateDecision("RoutingChannel", corporateWire),
				xmlModel.evaluateDecision("RoutingChannel", corporateWire));
		assertEquals(0, ((BigDecimal) directModel.evaluateDecision("SettlementFee", corporateWire))
				.compareTo((BigDecimal) xmlModel.evaluateDecision("SettlementFee", corporateWire)));
	}

	@Test
	void scenarioSynthesizerProducesRunnableTestsForSlaMatrix() throws Exception {
		Path dir = catalogDir();
		Path slaPath = dir.resolve("sla-escalation-matrix.decision");
		String originalSource = Files.readString(slaPath, StandardCharsets.UTF_8);
		DmnSource source = new DmnSource(DmnSourceId.of(slaPath.toUri().toString()),
				originalSource.getBytes(StandardCharsets.UTF_8));
		FilesystemDmnModelResolver resolver = new FilesystemDmnModelResolver(dir);

		DmnScenarioSynthesizer.SynthesisReport report = new DmnScenarioSynthesizer().synthesize(source, resolver);
		assertTrue(report.scenarios().size() >= 9,
				"Expected at least 9 witnesses covering the 9 UNIQUE SLA rules, got " + report.scenarios().size());

		String augmented = originalSource + "\n\n" + report.renderedDslTests();
		DmnSource augmentedSource = new DmnSource(DmnSourceId.of(slaPath.toUri().toString()),
				augmented.getBytes(StandardCharsets.UTF_8));
		DmnDslTestRunner.TestReport testReport = new DmnDslTestRunner().run(augmentedSource, resolver);
		assertTrue(testReport.allPassed(), "Synthesized SLA tests must pass round-trip: " + testReport.results());
	}
}
