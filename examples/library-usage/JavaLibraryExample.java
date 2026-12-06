import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.FilesystemDmnModelResolver;
import io.finmsg.dmn.compiler.cli.DmnDslTestRunner;
import io.finmsg.dmn.compiler.cli.DmnScenarioSynthesizer;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarDmnExporter;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarProducer;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import io.finmsg.dmn.dmnir.codec.DmnIrCanonicalizer;
import io.finmsg.dmn.frontend.xml.dmn.DmnVersion;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Copy-pasteable Java library reference demonstrating:
 * 1. Multi-file .decision compilation and direct evaluation (DmnCompiler)
 * 2. Inline DSL test execution (DmnDslTestRunner)
 * 3. Decision scenario witness synthesis (DmnScenarioSynthesizer)
 * 4. Portable DMNIR v1.0 emission, SHA-256 digesting, and DMN 1.6 XML export
 *
 * Verified continuously by PatternCatalogAndLibraryExamplesTest in dmn-compiler.
 */
public final class JavaLibraryExample {

	public static void main(String[] args) throws Exception {
		Path catalogDir = Path.of("examples", "pattern-catalog").toAbsolutePath();
		Path modelPath = catalogDir.resolve("payment-routing-and-fees.decision");

		DmnSource source = new DmnSource(DmnSourceId.of(modelPath.toUri().toString()), Files.readAllBytes(modelPath));
		FilesystemDmnModelResolver resolver = new FilesystemDmnModelResolver(catalogDir);

		// 1. Compile multi-file model once (resolves common-thresholds + iso-validation-lib)
		DmnCompiler compiler = new DmnCompiler();
		DmnCompilationResult compiled = compiler.compile(source, resolver, DmnCompilerOptions.optimized());
		if (compiled.hasErrors()) {
			throw new IllegalStateException("Compilation failed: " + compiled.diagnostics());
		}

		// Evaluate concrete structured record payload
		Map<String, Object> inputs = Map.of("Order", Map.of("Amount", new BigDecimal("200000"), "Currency", "USD",
				"Country", "US", "Segment", "CORPORATE"));
		var model = compiled.compiledModel().orElseThrow();
		System.out.println("RoutingChannel = " + model.evaluateDecision("RoutingChannel", inputs));
		System.out.println("SettlementFee  = " + model.evaluateDecision("SettlementFee", inputs));

		// 2. Execute embedded inline .decision test blocks
		DmnDslTestRunner.TestReport report = new DmnDslTestRunner().run(source, resolver);
		System.out.println("Inline tests passed: " + report.passed() + "/" + report.results().size());

		// 3. Synthesize minimal boundary witnesses for a decision-table model
		Path slaPath = catalogDir.resolve("sla-escalation-matrix.decision");
		DmnSource slaSource = new DmnSource(DmnSourceId.of(slaPath.toUri().toString()), Files.readAllBytes(slaPath));
		DmnScenarioSynthesizer.SynthesisReport synthesis = new DmnScenarioSynthesizer().synthesize(slaSource, resolver);
		System.out.println("Synthesized " + synthesis.scenarios().size() + " witnesses:\n" + synthesis.renderedDslTests());

		// 4. Produce portable DMNIR v1.0, compute canonical SHA-256, and export DMN 1.6 XML
		var produced = new DmnIrScalarProducer().produce(source, resolver);
		byte[] canonicalBytes = DmnIrCanonicalizer.canonicalBytes(produced.artifact());
		var verified = new DmnIrArtifactReader().read(canonicalBytes);
		System.out.println("DMNIR v1.0 SHA-256 = " + DmnIrCanonicalizer.sha256(verified.artifact()));

		var exported = new DmnIrScalarDmnExporter().export(verified, DmnVersion.DMN_1_6);
		System.out.println("Exported DMN 1.6 documents: " + exported.documents().keySet());
	}
}
