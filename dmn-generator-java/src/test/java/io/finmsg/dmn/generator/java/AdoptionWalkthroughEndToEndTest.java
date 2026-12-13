package io.finmsg.dmn.generator.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.cli.DmnDslCli;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * CI-tested end-to-end adoption walkthrough ({@code R16-10}):
 * {@code check -> test -> synthesize -> explain (--trace) -> replay diff -> package (DMNIR v1.0 + Generated Java)}.
 */
class AdoptionWalkthroughEndToEndTest {

	private static Path walkthroughDir() {
		Path direct = Path.of("examples", "adoption-walkthrough");
		return Files.isDirectory(direct) ? direct : Path.of("..", "examples", "adoption-walkthrough").normalize();
	}

	private static String runCli(String... args) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		int code = new DmnDslCli(new PrintStream(out), new PrintStream(err)).run(args);
		assertThat(code).as("CLI failed for %s; stderr: %s", String.join(" ", args), err).isZero();
		return out.toString();
	}

	@Test
	void endToEndAdoptionWorkflowCheckSynthesizeExplainDiffAndPackage(@TempDir Path tempDir) throws Exception {
		Path dir = walkthroughDir();
		Path v1 = dir.resolve("payment-release-v1.decision");
		Path v2 = dir.resolve("payment-release-v2.decision");
		Path dataset = dir.resolve("dataset.json");

		// 1. Check & Test baseline v1
		runCli("check", v1.toString());
		String testOut = runCli("test", v1.toString(), "--format", "json");
		assertThat(testOut).contains("\"ok\":true");

		// 2. Synthesize witness scenarios
		String synthOut = runCli("synthesize", v1.toString());
		assertThat(synthOut).contains("test ");

		// 3. Explain v1 with interpreter trace
		String evalOut = runCli("eval", v1.toString(), "--input",
				"{\"Payment\":{\"Amount\":150000,\"Currency\":\"USD\",\"Channel\":\"INSTANT\",\"CountryRisk\":\"HIGH\",\"Sanctioned\":false}}",
				"--trace", "--format", "json");
		assertThat(evalOut).contains("\"BLOCK_AND_ESCALATE\"").contains("\"matchedRuleIds\":[0, 1, 2, 3]")
				.contains("\"selectedRuleIds\":[0]");

		// 4. Bounded replay diff (v1 vs v2)
		String diffOut = runCli("diff", v1.toString(), v2.toString(), "--dataset", dataset.toString(), "--format",
				"json");
		assertThat(diffOut).contains("\"totalCases\":6").contains("\"outputChangedCases\":2")
				.contains("\"traceChangedOnlyCases\":1").contains("\"unchangedCases\":3").contains("\"errorCases\":0");

		// 5. Package default target: portable DMNIR v1.0 + Generated Java
		Path dmnirOut = tempDir.resolve("payment-release-v2.dmnir");
		String compileOut = runCli("compile", v2.toString(), "--out", dmnirOut.toString(), "--format", "json");
		assertThat(compileOut).contains("\"ok\":true").contains("\"sha256\"");
		assertThat(Files.size(dmnirOut)).isGreaterThan(0);

		var verifiedArtifact = new DmnIrArtifactReader().read(Files.readAllBytes(dmnirOut));
		assertThat(verifiedArtifact.artifact().getSchemaVersion().getMajor()).isEqualTo(1);

		DmnSource v2Source = new DmnSource(DmnSourceId.of(v2.toUri().toString()), Files.readAllBytes(v2));
		DmnCompilationResult compiledV2 = new DmnCompiler().compile(v2Source, new FilesystemDmnModelResolver(dir),
				DmnCompilerOptions.optimized());
		assertThat(compiledV2.isSuccess()).isTrue();
		DmnCompiledModel compiledModel = compiledV2.compiledModel().orElseThrow();
		DmnJavaGeneratorResult generatedJava = new DmnJavaGenerator().generate(
				compiledV2.optimizedRuntimeModel().orElseThrow(),
				DmnJavaGeneratorOptions.of("io.finmsg.examples.adoption", "PaymentReleaseV2Engine"));
		assertThat(generatedJava.mainClassName()).isEqualTo("io.finmsg.examples.adoption.PaymentReleaseV2Engine");
		assertThat(generatedJava.mainSource()).contains("class PaymentReleaseV2Engine").contains("evaluate");

		// Compile and execute the generated Java engine, verifying parity with the
		// interpreter
		Path classesDir = tempDir.resolve("generated-java");
		Class<?> engineClass = compileJavaSource(classesDir, generatedJava.mainClassName(), generatedJava.mainSource());
		GeneratedDecisionEngine engine = (GeneratedDecisionEngine) engineClass.getDeclaredConstructor().newInstance();

		int slotCount = compiledModel.optimizedModel().model().valueSlotCount();
		int paymentSlot = compiledModel.inputSlots().get("Payment");
		int riskTierSlot = compiledModel.decisionSlots().get("RiskTier");
		int eligibleSlot = compiledModel.decisionSlots().get("ComplianceEligible");
		int releaseActionSlot = compiledModel.decisionSlots().get("ReleaseAction");

		Map<String, Object> smallSepa = Map.of("Amount", new BigDecimal("1000"), "Currency", "EUR", "Channel", "SEPA",
				"CountryRisk", "LOW", "Sanctioned", false);
		Object[] smallSlots = new Object[slotCount];
		smallSlots[paymentSlot] = smallSepa;
		Object[] smallOut = engine.evaluate(smallSlots);
		assertThat(smallOut[riskTierSlot]).isEqualTo("LOW");
		assertThat(smallOut[eligibleSlot]).isEqualTo(true);
		assertThat(smallOut[releaseActionSlot]).isEqualTo("AUTO_RELEASE");
		assertThat(smallOut[releaseActionSlot])
				.isEqualTo(compiledModel.evaluateDecision("ReleaseAction", Map.of("Payment", smallSepa)));

		Map<String, Object> mediumSepa = Map.of("Amount", new BigDecimal("45000"), "Currency", "EUR", "Channel", "SEPA",
				"CountryRisk", "LOW", "Sanctioned", false);
		Object[] mediumSlots = new Object[slotCount];
		mediumSlots[paymentSlot] = mediumSepa;
		Object[] mediumOut = engine.evaluate(mediumSlots);
		assertThat(mediumOut[riskTierSlot]).isEqualTo("HIGH");
		assertThat(mediumOut[eligibleSlot]).isEqualTo(true);
		assertThat(mediumOut[releaseActionSlot]).isEqualTo("MANUAL_REVIEW");
		assertThat(mediumOut[releaseActionSlot])
				.isEqualTo(compiledModel.evaluateDecision("ReleaseAction", Map.of("Payment", mediumSepa)));
	}

	private static Class<?> compileJavaSource(Path outputDir, String fqcn, String sourceCode) throws Exception {
		Path sourceFile = outputDir.resolve(fqcn.replace('.', '/') + ".java");
		Files.createDirectories(sourceFile.getParent());
		Files.writeString(sourceFile, sourceCode, StandardCharsets.UTF_8);

		JavaCompiler javaCompiler = ToolProvider.getSystemJavaCompiler();
		assertThat(javaCompiler).withFailMessage("JDK JavaCompiler not available").isNotNull();

		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
		try (StandardJavaFileManager fileManager = javaCompiler.getStandardFileManager(diagnostics, null, null)) {
			Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjects(sourceFile.toFile());
			JavaCompiler.CompilationTask task = javaCompiler.getTask(null, fileManager, diagnostics,
					List.of("-d", outputDir.toString(), "-encoding", "UTF-8"), null, units);
			boolean ok = Boolean.TRUE.equals(task.call());
			assertThat(ok).withFailMessage("Generated Java compilation failed: %s", diagnostics.getDiagnostics())
					.isTrue();
		}

		URLClassLoader loader = new URLClassLoader(new URL[]{outputDir.toUri().toURL()},
				AdoptionWalkthroughEndToEndTest.class.getClassLoader());
		return loader.loadClass(fqcn);
	}
}
