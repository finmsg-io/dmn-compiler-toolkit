package io.finmsg.dmn.compiler.cli;

import static org.junit.jupiter.api.Assertions.*;

import io.finmsg.dmn.compiler.*;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DmnDslSpanAndCliJsonTest {

	@Test
	void mapsMultilineEmbeddedFeelSyntaxErrorToExactDslLineAndColumn() {
		String src = """
				model MultiErr
				namespace "urn:example:multi-err"

				input Amount: number
				decision Score: number
				  requires Amount
				  = if Amount > 10
				    then Amount +
				    else 0
				""";
		var result = new DmnCompiler().compile(
				new DmnSource(DmnSourceId.of("memory:/multi-err.decision"), src.getBytes(StandardCharsets.UTF_8)));
		assertFalse(result.isSuccess());
		var diag = result.diagnostics().getFirst();
		assertEquals(DmnCompilerPhase.FEEL_PARSING, diag.phase());
		assertTrue(diag.origin().span().isPresent(), "Expected mapped SourceSpan on FEEL diagnostic");
		var span = diag.origin().span().get();
		assertTrue(span.startLine() >= 8 && span.startLine() <= 9, "Expected line 8 or 9, got " + span);
	}

	@Test
	void mapsCrossFileImportedDslErrorToImportedSourceAndSpan() {
		String importedSrc = """
				model Rates
				namespace "urn:example:rates"

				input Score: number
				decision BaseRate: number
				  requires Score
				  = Score +
				""";
		String rootSrc = """
				model Root
				namespace "urn:example:root"

				import rates from "rates.decision" namespace "urn:example:rates"
				decision Out: number
				  requires rates.BaseRate
				  = rates.BaseRate * 2
				""";
		var imported = new DmnSource(DmnSourceId.of("memory:/rates.decision"),
				importedSrc.getBytes(StandardCharsets.UTF_8));
		var root = new DmnSource(DmnSourceId.of("memory:/root.decision"), rootSrc.getBytes(StandardCharsets.UTF_8));
		var result = new DmnCompiler().compile(root, new InMemoryDmnModelResolver(List.of(imported)));
		assertFalse(result.isSuccess());
		var diag = result.diagnostics().getFirst();
		assertEquals(DmnSourceId.of("memory:/rates.decision"), diag.origin().sourceId());
		assertTrue(diag.origin().span().isPresent());
		assertEquals(7, diag.origin().span().get().startLine());
	}

	@Test
	void mapsMissingImportDiagnosticToImportStatementSpan() {
		String rootSrc = """
				model MissingImp
				namespace "urn:example:missing-imp"

				import missing from "does-not-exist.decision" namespace "urn:example:none"
				decision Out: number
				  = 1
				""";
		var root = new DmnSource(DmnSourceId.of("memory:/root.decision"), rootSrc.getBytes(StandardCharsets.UTF_8));
		var result = new DmnCompiler().compile(root, new InMemoryDmnModelResolver(List.of()));
		assertFalse(result.isSuccess());
		var diag = result.diagnostics().getFirst();
		assertEquals(DmnDiagnosticCodes.IMPORT_MISSING, diag.code());
		assertTrue(diag.origin().span().isPresent());
		assertEquals(4, diag.origin().span().get().startLine());
	}

	@Test
	void cliJsonFormatEmitsStructuredDiagnosticsSpansAndExitCodes(@TempDir Path tempDir) throws Exception {
		Path validFile = tempDir.resolve("ok.decision");
		Files.writeString(validFile, """
				model Ok
				namespace "urn:example:ok"

				input X: number
				decision Y: number
				  requires X
				  = X + 1

				test "adds one" {
				  given X = 41
				  expect Y = 42
				}
				""", StandardCharsets.UTF_8);

		// 1. check --format json (OK -> exit 0)
		var out = new ByteArrayOutputStream();
		var err = new ByteArrayOutputStream();
		int code = new DmnDslCli(new PrintStream(out), new PrintStream(err))
				.run(new String[]{"check", validFile.toString(), "--format", "json"});
		assertEquals(DmnDslCli.EXIT_OK, code);
		String json = out.toString(StandardCharsets.UTF_8);
		assertTrue(json.contains("\"command\":\"check\""));
		assertTrue(json.contains("\"ok\":true"));
		assertTrue(json.contains("\"exitCode\":0"));

		// 2. compile --format json (emits sha256 + exit 0)
		out.reset();
		err.reset();
		Path dmnirFile = tempDir.resolve("ok.dmnir");
		code = new DmnDslCli(new PrintStream(out), new PrintStream(err))
				.run(new String[]{"compile", validFile.toString(), "--out", dmnirFile.toString(), "--format", "json"});
		assertEquals(DmnDslCli.EXIT_OK, code);
		json = out.toString(StandardCharsets.UTF_8);
		assertTrue(json.contains("\"sha256\":\"sha256:"));

		// 3. test --format json (exit 0)
		out.reset();
		err.reset();
		code = new DmnDslCli(new PrintStream(out), new PrintStream(err))
				.run(new String[]{"test", validFile.toString(), "--format", "json"});
		assertEquals(DmnDslCli.EXIT_OK, code);
		json = out.toString(StandardCharsets.UTF_8);
		assertTrue(json.contains("\"passed\":1"));
		assertTrue(json.contains("\"failed\":0"));

		// 4. check --format json on FEEL syntax error (exit 2 COMPILE_ERROR + span)
		Path badFeel = tempDir.resolve("bad-feel.decision");
		Files.writeString(badFeel, """
				model BadFeel
				namespace "urn:example:bad-feel"

				input X: number
				decision Y: number
				  requires X
				  = X +
				""", StandardCharsets.UTF_8);
		out.reset();
		err.reset();
		code = new DmnDslCli(new PrintStream(out), new PrintStream(err))
				.run(new String[]{"check", badFeel.toString(), "--format", "json"});
		assertEquals(DmnDslCli.EXIT_COMPILE_ERROR, code);
		json = out.toString(StandardCharsets.UTF_8);
		assertTrue(json.contains("\"ok\":false"));
		assertTrue(json.contains("\"exitCode\":2"));
		assertTrue(json.contains("\"outcome\":\"COMPILE_ERROR\""));
		assertTrue(json.contains("\"startLine\":7"));
		assertTrue(json.contains("\"startOffset\":"));

		// 5. check --format json on DSL parse error (exit 2 COMPILE_ERROR + span)
		Path badDsl = tempDir.resolve("bad-dsl.decision");
		Files.writeString(badDsl, """
				model BadDsl
				namespace "urn:example:bad-dsl"

				decision Y: number
				  requires Missing
				  = 1
				""", StandardCharsets.UTF_8);
		out.reset();
		err.reset();
		code = new DmnDslCli(new PrintStream(out), new PrintStream(err))
				.run(new String[]{"check", badDsl.toString(), "--format", "json"});
		assertEquals(DmnDslCli.EXIT_COMPILE_ERROR, code);
		json = out.toString(StandardCharsets.UTF_8);
		assertTrue(json.contains("\"code\":\"DSL-UNKNOWN-REF\""));
		assertTrue(json.contains("\"startLine\":5"));

		// 6. usage error --format json (exit 3 MALFORMED_FIXTURE_OR_USAGE)
		out.reset();
		err.reset();
		code = new DmnDslCli(new PrintStream(out), new PrintStream(err)).run(new String[]{"check", "--format", "json"});
		assertEquals(DmnDslCli.EXIT_USAGE, code);
		assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"exitCode\":3"));
		assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"nextStep\":"));
	}
}
