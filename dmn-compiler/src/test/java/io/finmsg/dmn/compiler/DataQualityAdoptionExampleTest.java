package io.finmsg.dmn.compiler;

import static org.junit.jupiter.api.Assertions.*;

import io.finmsg.dmn.compiler.cli.DmnDslTestRunner;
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
 * End-to-end verification of the Release 1.3.0 bounded Data Quality adoption
 * example ({@code examples/data-quality-adoption/}).
 */
class DataQualityAdoptionExampleTest {

	private static Path exampleDir() {
		Path candidate = Path.of("examples", "data-quality-adoption");
		if (Files.isDirectory(candidate)) {
			return candidate;
		}
		return Path.of("..", "examples", "data-quality-adoption").normalize();
	}

	@Test
	void endToEndAdoptionWorkflowPassesFormattingTestsDmnIrV1AndDmn16XmlRoundTrip() throws Exception {
		Path dir = exampleDir();
		Path libPath = dir.resolve("dq-library.decision");
		Path modelPath = dir.resolve("payment-quality-check.decision");
		assertTrue(Files.isRegularFile(libPath), "Missing " + libPath);
		assertTrue(Files.isRegularFile(modelPath), "Missing " + modelPath);

		// 1. Comment-preserving formatting idempotence for both files
		DmnDslReader reader = new DmnDslReader();
		for (Path file : List.of(libPath, modelPath)) {
			String src = Files.readString(file, StandardCharsets.UTF_8);
			String fmt1 = DmnDslFormatter.format(reader.parse(src));
			String fmt2 = DmnDslFormatter.format(reader.parse(fmt1));
			assertEquals(fmt1, fmt2, "Formatter must be idempotent on " + file.getFileName());
			assertTrue(fmt1.contains("// "), "Comments must be preserved on " + file.getFileName());
		}

		// 2. Inline tests pass with multi-file import resolution
		DmnSource rootSource = new DmnSource(DmnSourceId.of(modelPath.toUri().toString()),
				Files.readAllBytes(modelPath));
		FilesystemDmnModelResolver resolver = new FilesystemDmnModelResolver(dir);
		DmnDslTestRunner.TestReport report = new DmnDslTestRunner().run(rootSource, resolver);
		assertEquals(3, report.results().size(), "Expected 3 inline tests");
		assertTrue(report.allPassed(), "Inline tests failed: " + report.results());

		// 3. Produce DMNIR v1.0, canonicalize, compute SHA-256, and re-verify
		var produced = new DmnIrScalarProducer().produce(rootSource, resolver);
		byte[] canonicalBytes = DmnIrCanonicalizer.canonicalBytes(produced.artifact());
		var verified = new DmnIrArtifactReader().read(canonicalBytes);
		assertEquals(1, verified.artifact().getSchemaVersion().getMajor());
		assertEquals(0, verified.artifact().getSchemaVersion().getMinor());
		String sha256 = DmnIrCanonicalizer.sha256(verified.artifact());
		assertTrue(sha256.startsWith("sha256:") && sha256.length() == 71);

		// 4. Adapt DMNIR -> RuntimeModel & verify direct compilation parity
		DmnCompiler compiler = new DmnCompiler();
		DmnCompilationResult direct = compiler.compile(rootSource, resolver, DmnCompilerOptions.optimized());
		assertFalse(direct.hasErrors(), "Direct compilation errors: " + direct.diagnostics());
		assertFalse(new DmnIrRuntimeAdapter().adapt(verified).runtimeModel().decisions().isEmpty());

		// 5. Export conforming DMN 1.6 XML from DMNIR alone and verify round-trip
		// evaluation parity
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

		Map<String, Object> cleanPayment = Map.of("Payment", Map.of("Reference", "PAY-2026-0001", "Currency", "EUR",
				"Amount", new BigDecimal("2500"), "DebtorIban", "DE89370400440532013000"));
		Map<String, Object> highValuePayment = Map.of("Payment", Map.of("Reference", "PAY-2026-0002", "Currency", "USD",
				"Amount", new BigDecimal("250000"), "DebtorIban", "GB82WEST12345698765432"));
		Map<String, Object> badPayment = Map.of("Payment", Map.of("Reference", "PAY-2026-0003", "Currency", "XXX",
				"Amount", new BigDecimal("500"), "DebtorIban", "SHORT"));

		for (Map<String, Object> inputs : List.of(cleanPayment, highValuePayment, badPayment)) {
			Object directScore = direct.compiledModel().orElseThrow().evaluateDecision("QualityScore", inputs);
			Object xmlScore = xmlCompiled.compiledModel().orElseThrow().evaluateDecision("QualityScore", inputs);
			assertEquals(directScore, xmlScore);

			Object directRelease = direct.compiledModel().orElseThrow().evaluateDecision("ReleaseDecision", inputs);
			Object xmlRelease = xmlCompiled.compiledModel().orElseThrow().evaluateDecision("ReleaseDecision", inputs);
			assertEquals(directRelease, xmlRelease);
		}
	}
}
