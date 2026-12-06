package io.finmsg.dmn.compiler.cli;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarDmnExporter;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarProducer;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import io.finmsg.dmn.frontend.dsl.DmnDslDiagnostic;
import io.finmsg.dmn.frontend.dsl.DmnDslParseException;
import io.finmsg.dmn.frontend.dsl.DmnDslReader;
import io.finmsg.dmn.frontend.dsl.SourceSpan;
import io.finmsg.dmn.frontend.xml.dmn.DmnVersion;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Command-line interface for authoring, checking, formatting, testing,
 * compiling, and exporting {@code .decision} DSL and DMN models.
 *
 * <p>
 * Supports {@code --format text} (default) and {@code --format json} for
 * machine-readable structured diagnostics with full {@link SourceSpan} ranges.
 *
 * <p>
 * Exit codes:
 * <ul>
 * <li>{@code 0}: success</li>
 * <li>{@code 1}: parse, semantic, compile, test, or export failure</li>
 * <li>{@code 2}: CLI usage / argument error</li>
 * </ul>
 */
public final class DmnDslCli {

	public static final int EXIT_OK = 0;
	public static final int EXIT_FAILURE = 1;
	public static final int EXIT_USAGE = 2;

	private final PrintStream out;
	private final PrintStream err;

	public DmnDslCli(PrintStream out, PrintStream err) {
		this.out = Objects.requireNonNull(out, "out");
		this.err = Objects.requireNonNull(err, "err");
	}

	public static void main(String[] args) {
		int code = new DmnDslCli(System.out, System.err).run(args);
		if (code != 0) {
			System.exit(code);
		}
	}

	public int run(String[] args) {
		if (args == null || args.length == 0 || args[0].equals("-h") || args[0].equals("--help")) {
			printUsage();
			return args != null && args.length > 0 ? EXIT_OK : EXIT_USAGE;
		}
		boolean json = false;
		List<String> positional = new ArrayList<>();
		for (int i = 0; i < args.length; i++) {
			if (args[i].equals("--format")) {
				if (i + 1 >= args.length) {
					return usageError(args[0], false, "Missing value for --format (supported: text, json)");
				}
				String mode = args[++i];
				if (mode.equals("json")) {
					json = true;
				} else if (mode.equals("text")) {
					json = false;
				} else {
					return usageError(args[0], false,
							"Unsupported --format value: " + mode + " (supported: text, json)");
				}
			} else {
				positional.add(args[i]);
			}
		}
		if (positional.isEmpty()) {
			printUsage();
			return EXIT_USAGE;
		}
		String[] cleanArgs = positional.toArray(String[]::new);
		String cmd = cleanArgs[0];
		try {
			return switch (cmd) {
				case "check" -> runCheck(cleanArgs, json);
				case "format" -> runFormat(cleanArgs, json);
				case "test" -> runTest(cleanArgs, json);
				case "synthesize" -> runSynthesize(cleanArgs, json);
				case "compile" -> runCompile(cleanArgs, json);
				case "export" -> runExport(cleanArgs, json);
				default -> {
					if (json) {
						out.println("{\"command\":" + jsonStr(cmd) + ",\"ok\":false,\"exitCode\":2,\"error\":"
								+ jsonStr("Unknown command: " + cmd) + "}");
					} else {
						err.println("Unknown command: " + cmd);
						printUsage();
					}
					yield EXIT_USAGE;
				}
			};
		} catch (Exception e) {
			return failureFromException(cmd, cleanArgs.length > 1 ? cleanArgs[1] : null, json, e);
		}
	}

	private int runCheck(String[] args, boolean json) throws Exception {
		if (args.length != 2) {
			return usageError("check", json, "Usage: check <file> [--format text|json]");
		}
		Path file = Path.of(args[1]).toAbsolutePath().normalize();
		DmnSource src = readSource(file);
		DmnModelResolver resolver = new FilesystemDmnModelResolver(file.getParent());
		DmnCompilationResult result = new DmnCompiler().compile(src, resolver, DmnCompilerOptions.optimized());
		if (!result.isSuccess()) {
			if (json) {
				out.println(formatCompilerDiagnosticsJson("check", file, result.diagnostics()));
			} else {
				for (var diag : result.diagnostics()) {
					err.println(formatDiagnosticText(diag));
				}
			}
			return EXIT_FAILURE;
		}
		int modelCount = result.loadedModels().models().size();
		if (json) {
			out.println("{\"command\":\"check\",\"ok\":true,\"exitCode\":0,\"file\":" + jsonStr(file.toString())
					+ ",\"modelCount\":" + modelCount + ",\"diagnostics\":[]}");
		} else {
			out.println("OK: " + file.getFileName() + " (" + modelCount + " model(s))");
		}
		return EXIT_OK;
	}

	private int runFormat(String[] args, boolean json) throws Exception {
		if (args.length < 2 || args.length > 3) {
			return usageError("format", json, "Usage: format <file.decision> [--write] [--format text|json]");
		}
		Path file = Path.of(args[1]).toAbsolutePath().normalize();
		boolean writeInPlace = args.length == 3 && args[2].equals("--write");
		if (args.length == 3 && !writeInPlace) {
			return usageError("format", json, "Unknown option: " + args[2]);
		}
		String content = Files.readString(file, StandardCharsets.UTF_8);
		String formatted = new DmnDslReader().format(content);
		if (writeInPlace) {
			Files.writeString(file, formatted, StandardCharsets.UTF_8);
			if (json) {
				out.println("{\"command\":\"format\",\"ok\":true,\"exitCode\":0,\"file\":" + jsonStr(file.toString())
						+ ",\"written\":true}");
			} else {
				out.println("Formatted " + file);
			}
		} else {
			if (json) {
				out.println("{\"command\":\"format\",\"ok\":true,\"exitCode\":0,\"file\":" + jsonStr(file.toString())
						+ ",\"written\":false,\"formatted\":" + jsonStr(formatted) + "}");
			} else {
				out.print(formatted);
			}
		}
		return EXIT_OK;
	}

	private int runTest(String[] args, boolean json) throws Exception {
		if (args.length != 2) {
			return usageError("test", json, "Usage: test <file.decision> [--format text|json]");
		}
		Path file = Path.of(args[1]).toAbsolutePath().normalize();
		DmnSource src = readSource(file);
		DmnModelResolver resolver = new FilesystemDmnModelResolver(file.getParent());
		DmnDslTestRunner.TestReport report = new DmnDslTestRunner().run(src, resolver);
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"test\",\"ok\":").append(report.allPassed()).append(",\"exitCode\":")
					.append(report.allPassed() ? EXIT_OK : EXIT_FAILURE).append(",\"passed\":").append(report.passed())
					.append(",\"failed\":").append(report.failed()).append(",\"total\":").append(report.total())
					.append(",\"results\":[");
			for (int i = 0; i < report.results().size(); i++) {
				if (i > 0) {
					sb.append(',');
				}
				var r = report.results().get(i);
				sb.append("{\"testName\":").append(jsonStr(r.testName())).append(",\"passed\":").append(r.passed())
						.append(",\"failures\":[");
				for (int j = 0; j < r.failures().size(); j++) {
					if (j > 0) {
						sb.append(',');
					}
					sb.append(jsonStr(r.failures().get(j)));
				}
				sb.append("]}");
			}
			sb.append("]}");
			out.println(sb);
		} else {
			for (var result : report.results()) {
				if (result.passed()) {
					out.println("PASS: " + result.testName());
				} else {
					err.println("FAIL: " + result.testName());
					for (String failure : result.failures()) {
						err.println("  - " + failure);
					}
				}
			}
			out.println("Tests: " + report.passed() + "/" + report.total() + " passed, " + report.failed() + " failed");
		}
		return report.allPassed() ? EXIT_OK : EXIT_FAILURE;
	}

	private int runSynthesize(String[] args, boolean json) throws Exception {
		if (args.length != 2) {
			return usageError("synthesize", json, "Usage: synthesize <file.decision> [--format text|json]");
		}
		Path file = Path.of(args[1]).toAbsolutePath().normalize();
		DmnSource src = readSource(file);
		DmnModelResolver resolver = new FilesystemDmnModelResolver(file.getParent());
		DmnScenarioSynthesizer.SynthesisReport report = new DmnScenarioSynthesizer().synthesize(src, resolver);
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"synthesize\",\"ok\":true,\"exitCode\":0,\"modelName\":")
					.append(jsonStr(report.modelName())).append(",\"totalRules\":").append(report.totalRules())
					.append(",\"reachableRules\":").append(report.reachableRules()).append(",\"scenarioCount\":")
					.append(report.scenarios().size()).append(",\"renderedDslTests\":")
					.append(jsonStr(report.renderedDslTests())).append("}");
			out.println(sb);
		} else {
			out.println("// Synthesized " + report.scenarios().size() + " scenario(s) for " + report.modelName() + " ("
					+ report.reachableRules() + "/" + report.totalRules() + " table rules matched)");
			out.print(report.renderedDslTests());
		}
		return EXIT_OK;
	}

	private int runCompile(String[] args, boolean json) throws Exception {
		if (args.length != 4 || !args[2].equals("--out")) {
			return usageError("compile", json, "Usage: compile <file> --out <output.dmnir> [--format text|json]");
		}
		Path file = Path.of(args[1]).toAbsolutePath().normalize();
		Path outFile = Path.of(args[3]).toAbsolutePath().normalize();
		DmnSource src = readSource(file);
		DmnModelResolver resolver = new FilesystemDmnModelResolver(file.getParent());
		DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrScalarProducer().produce(src, resolver);
		byte[] bytes = verified.canonicalBytes();
		if (outFile.getParent() != null) {
			Files.createDirectories(outFile.getParent());
		}
		Files.write(outFile, bytes);
		if (json) {
			out.println("{\"command\":\"compile\",\"ok\":true,\"exitCode\":0,\"output\":" + jsonStr(outFile.toString())
					+ ",\"bytes\":" + bytes.length + ",\"sha256\":" + jsonStr(verified.sha256()) + "}");
		} else {
			out.println("Compiled " + file.getFileName() + " -> " + outFile + " (" + bytes.length + " bytes)");
		}
		return EXIT_OK;
	}

	private int runExport(String[] args, boolean json) throws Exception {
		if (args.length < 4 || !args[2].equals("--out")) {
			return usageError("export", json,
					"Usage: export <file.dmnir|file.decision> --out <outDir> [--dmn-version 1.6|1.5|1.3] [--format text|json]");
		}
		Path file = Path.of(args[1]).toAbsolutePath().normalize();
		Path outDir = Path.of(args[3]).toAbsolutePath().normalize();
		DmnVersion version = DmnVersion.DMN_1_6;
		if (args.length == 6 && args[4].equals("--dmn-version")) {
			version = switch (args[5]) {
				case "1.6" -> DmnVersion.DMN_1_6;
				case "1.5" -> DmnVersion.DMN_1_5;
				case "1.3" -> DmnVersion.DMN_1_3;
				default -> null;
			};
			if (version == null) {
				return usageError("export", json,
						"Unsupported DMN version: " + args[5] + " (supported: 1.6, 1.5, 1.3)");
			}
		} else if (args.length != 4) {
			return usageError("export", json,
					"Usage: export <file.dmnir|file.decision> --out <outDir> [--dmn-version 1.6|1.5|1.3] [--format text|json]");
		}

		DmnIrArtifactReader.VerifiedArtifact verified;
		if (file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".dmnir")) {
			verified = new DmnIrArtifactReader().read(Files.readAllBytes(file));
		} else {
			DmnSource src = readSource(file);
			DmnModelResolver resolver = new FilesystemDmnModelResolver(file.getParent());
			verified = new DmnIrScalarProducer().produce(src, resolver);
		}

		var bundle = new DmnIrScalarDmnExporter().export(verified, version);
		Files.createDirectories(outDir);
		for (var doc : bundle.documents().entrySet()) {
			Files.writeString(outDir.resolve(doc.getKey()), doc.getValue(), StandardCharsets.UTF_8);
		}
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"export\",\"ok\":true,\"exitCode\":0,\"dmnVersion\":")
					.append(jsonStr(version.name())).append(",\"outDir\":").append(jsonStr(outDir.toString()))
					.append(",\"rootDocument\":").append(jsonStr(bundle.rootDocument())).append(",\"files\":[");
			int idx = 0;
			for (String name : bundle.documents().keySet()) {
				if (idx++ > 0) {
					sb.append(',');
				}
				sb.append(jsonStr(name));
			}
			sb.append("]}");
			out.println(sb);
		} else {
			out.println("Exported " + bundle.documents().size() + " " + version + " DMN file(s) to " + outDir
					+ " (root: " + bundle.rootDocument() + ")");
		}
		return EXIT_OK;
	}

	private int usageError(String cmd, boolean json, String message) {
		if (json) {
			out.println("{\"command\":" + jsonStr(cmd) + ",\"ok\":false,\"exitCode\":2,\"error\":" + jsonStr(message)
					+ "}");
		} else {
			err.println(message);
		}
		return EXIT_USAGE;
	}

	private int failureFromException(String cmd, String fileArg, boolean json, Exception e) {
		DmnDslParseException dslParse = findDslParseException(e);
		if (json) {
			if (dslParse != null) {
				String sourceUri = fileArg == null
						? ""
						: Path.of(fileArg).toAbsolutePath().normalize().toUri().toString();
				out.println(formatDslDiagnosticsJson(cmd, sourceUri, dslParse.diagnostics()));
			} else {
				out.println("{\"command\":" + jsonStr(cmd) + ",\"ok\":false,\"exitCode\":1,\"diagnostics\":[{"
						+ "\"severity\":\"ERROR\",\"phase\":\"CLI\",\"code\":\"CLI_ERROR\",\"message\":"
						+ jsonStr(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()) + "}]}");
			}
		} else {
			err.println("Error: " + e.getMessage());
		}
		return EXIT_FAILURE;
	}

	private static DmnDslParseException findDslParseException(Throwable t) {
		Throwable cur = t;
		while (cur != null) {
			if (cur instanceof DmnDslParseException dpe) {
				return dpe;
			}
			cur = cur.getCause();
		}
		return null;
	}

	private static String formatDiagnosticText(DmnCompilerDiagnostic diag) {
		if (diag.origin().span().isPresent()) {
			return "[" + diag.code() + "] " + diag.origin().sourceId() + ":" + diag.origin().span().get() + " - "
					+ diag.message();
		}
		return diag.toString();
	}

	private static String formatCompilerDiagnosticsJson(String cmd, Path file,
			List<DmnCompilerDiagnostic> diagnostics) {
		StringBuilder sb = new StringBuilder();
		sb.append("{\"command\":").append(jsonStr(cmd)).append(",\"ok\":false,\"exitCode\":1,\"file\":")
				.append(jsonStr(file.toString())).append(",\"diagnostics\":[");
		for (int i = 0; i < diagnostics.size(); i++) {
			if (i > 0) {
				sb.append(',');
			}
			DmnCompilerDiagnostic d = diagnostics.get(i);
			sb.append("{\"severity\":").append(jsonStr(d.severity().name())).append(",\"phase\":")
					.append(jsonStr(d.phase().name())).append(",\"code\":").append(jsonStr(d.code()))
					.append(",\"message\":").append(jsonStr(d.message())).append(",\"source\":")
					.append(jsonStr(d.origin().sourceId().toString()));
			if (d.origin().span().isPresent()) {
				sb.append(",\"span\":");
				appendSpanJson(sb, d.origin().span().get());
			}
			sb.append('}');
		}
		sb.append("]}");
		return sb.toString();
	}

	private static String formatDslDiagnosticsJson(String cmd, String sourceUri, List<DmnDslDiagnostic> diagnostics) {
		StringBuilder sb = new StringBuilder();
		sb.append("{\"command\":").append(jsonStr(cmd)).append(",\"ok\":false,\"exitCode\":1,\"diagnostics\":[");
		for (int i = 0; i < diagnostics.size(); i++) {
			if (i > 0) {
				sb.append(',');
			}
			DmnDslDiagnostic d = diagnostics.get(i);
			sb.append("{\"severity\":\"ERROR\",\"phase\":\"DSL_PARSING\",\"code\":").append(jsonStr(d.code()))
					.append(",\"message\":").append(jsonStr(d.message())).append(",\"source\":")
					.append(jsonStr(sourceUri)).append(",\"span\":");
			appendSpanJson(sb, d.span());
			sb.append('}');
		}
		sb.append("]}");
		return sb.toString();
	}

	private static void appendSpanJson(StringBuilder sb, SourceSpan span) {
		sb.append("{\"startLine\":").append(span.startLine()).append(",\"startColumn\":").append(span.startColumn())
				.append(",\"endLine\":").append(span.endLine()).append(",\"endColumn\":").append(span.endColumn())
				.append(",\"startOffset\":").append(span.startOffset()).append(",\"endOffset\":")
				.append(span.endOffset()).append('}');
	}

	private static String jsonStr(String value) {
		if (value == null) {
			return "null";
		}
		StringBuilder sb = new StringBuilder(value.length() + 2);
		sb.append('"');
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
				case '"' -> sb.append("\\\"");
				case '\\' -> sb.append("\\\\");
				case '\b' -> sb.append("\\b");
				case '\f' -> sb.append("\\f");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\t' -> sb.append("\\t");
				default -> {
					if (c < 0x20) {
						sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
					} else {
						sb.append(c);
					}
				}
			}
		}
		sb.append('"');
		return sb.toString();
	}

	private static DmnSource readSource(Path file) throws Exception {
		return new DmnSource(DmnSourceId.of(file.toUri().toString()), Files.readAllBytes(file));
	}

	private void printUsage() {
		out.println("""
				Usage: dmn-dsl <command> [options] [--format text|json]
				Commands:
				  check   <file>                                          Parse and compile model + imports
				  format  <file.decision> [--write]                       Format .decision canonically
				  test    <file.decision>                                 Run inline test blocks
				  compile <file> --out <model.dmnir>                      Compile to portable .dmnir artifact
				  export  <file.dmnir|file.decision> --out <dir> [--dmn-version 1.6|1.5|1.3]
				                                                          Export conforming DMN XML (default 1.6)
				Options:
				  --format text|json                                      Output format (default: text)
				""");
	}
}
