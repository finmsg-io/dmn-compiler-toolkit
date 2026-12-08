package io.finmsg.dmn.compiler.cli;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.dmnir.DmnIrProductionException;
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

	public static final String CLI_VERSION = "1.5.0";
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
		boolean showVersion = false;
		boolean showHelp = false;
		Path importPath = null;
		List<String> positional = new ArrayList<>();
		for (int i = 0; i < args.length; i++) {
			String arg = args[i];
			if (arg.equals("--format")) {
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
			} else if (arg.startsWith("--format=")) {
				String mode = arg.substring("--format=".length());
				if (mode.equals("json")) {
					json = true;
				} else if (mode.equals("text")) {
					json = false;
				} else {
					return usageError(args[0], false,
							"Unsupported --format value: " + mode + " (supported: text, json)");
				}
			} else if (arg.equals("-I") || arg.equals("--import-path")) {
				if (i + 1 >= args.length) {
					return usageError(args[0], json, "Missing directory after " + arg);
				}
				importPath = Path.of(args[++i]).toAbsolutePath().normalize();
			} else if (arg.startsWith("--import-path=")) {
				importPath = Path.of(arg.substring("--import-path=".length())).toAbsolutePath().normalize();
			} else if (arg.equals("-V") || arg.equals("--version")) {
				showVersion = true;
			} else if (arg.equals("-h") || arg.equals("--help")) {
				showHelp = true;
			} else {
				positional.add(arg);
			}
		}
		if (showVersion) {
			if (json) {
				out.println("{\"command\":\"version\",\"ok\":true,\"exitCode\":0,\"version\":" + jsonStr(CLI_VERSION)
						+ "}");
			} else {
				out.println("dmnc " + CLI_VERSION);
			}
			return EXIT_OK;
		}
		if (showHelp) {
			printUsage();
			return EXIT_OK;
		}
		if (positional.isEmpty()) {
			printUsage();
			return EXIT_USAGE;
		}
		String[] cleanArgs = positional.toArray(String[]::new);
		String cmd = cleanArgs[0];
		try {
			return switch (cmd) {
				case "check" -> runCheck(cleanArgs, json, importPath);
				case "format" -> runFormat(cleanArgs, json);
				case "test" -> runTest(cleanArgs, json, importPath);
				case "synthesize" -> runSynthesize(cleanArgs, json);
				case "inspect" -> runInspect(cleanArgs, json, importPath);
				case "compile" -> runCompile(cleanArgs, json, importPath);
				case "export" -> runExport(cleanArgs, json, importPath);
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

	private static DmnModelResolver resolverFor(Path file, Path importPath) {
		return new FilesystemDmnModelResolver(importPath != null ? importPath : file.getParent());
	}

	private int runCheck(String[] args, boolean json, Path importPath) throws Exception {
		boolean strict = false;
		Path file = null;
		for (int i = 1; i < args.length; i++) {
			if (args[i].equals("--strict")) {
				strict = true;
			} else if (args[i].startsWith("-")) {
				return usageError("check", json, "Unknown option: " + args[i]);
			} else if (file == null) {
				file = Path.of(args[i]).toAbsolutePath().normalize();
			} else {
				return usageError("check", json, "Usage: check <file> [--strict] [-I <dir>] [--format text|json]");
			}
		}
		if (file == null) {
			return usageError("check", json, "Usage: check <file> [--strict] [-I <dir>] [--format text|json]");
		}
		DmnSource src = readSource(file);
		DmnModelResolver resolver = resolverFor(file, importPath);
		DmnCompilationResult result = new DmnCompiler().compile(src, resolver, DmnCompilerOptions.optimized());
		boolean failed = !result.isSuccess() || (strict && !result.diagnostics().isEmpty());
		if (failed) {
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
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"check\",\"ok\":true,\"exitCode\":0,\"file\":").append(jsonStr(file.toString()))
					.append(",\"modelCount\":").append(modelCount).append(",\"diagnostics\":[");
			for (int i = 0; i < result.diagnostics().size(); i++) {
				if (i > 0) {
					sb.append(',');
				}
				appendCompilerDiagJson(sb, result.diagnostics().get(i));
			}
			sb.append("]}");
			out.println(sb);
		} else {
			for (var diag : result.diagnostics()) {
				err.println(formatDiagnosticText(diag));
			}
			out.println("OK: " + file.getFileName() + " (" + modelCount + " model(s))");
		}
		return EXIT_OK;
	}

	private int runFormat(String[] args, boolean json) throws Exception {
		boolean writeInPlace = false;
		boolean checkOnly = false;
		Path file = null;
		for (int i = 1; i < args.length; i++) {
			switch (args[i]) {
				case "--write" -> writeInPlace = true;
				case "--check" -> checkOnly = true;
				default -> {
					if (args[i].startsWith("-")) {
						return usageError("format", json, "Unknown option: " + args[i]);
					}
					if (file == null) {
						file = Path.of(args[i]).toAbsolutePath().normalize();
					} else {
						return usageError("format", json,
								"Usage: format <file.decision> [--write|--check] [--format text|json]");
					}
				}
			}
		}
		if (file == null || (writeInPlace && checkOnly)) {
			return usageError("format", json, "Usage: format <file.decision> [--write|--check] [--format text|json]");
		}
		String content = Files.readString(file, StandardCharsets.UTF_8);
		String formatted = new DmnDslReader().format(content);
		boolean changed = !formatted.equals(content);
		if (checkOnly) {
			int code = changed ? EXIT_FAILURE : EXIT_OK;
			if (json) {
				out.println("{\"command\":\"format\",\"ok\":" + (!changed) + ",\"exitCode\":" + code + ",\"file\":"
						+ jsonStr(file.toString()) + ",\"written\":false,\"changed\":" + changed + "}");
			} else if (changed) {
				err.println("Not formatted: " + file);
			} else {
				out.println("Formatted OK: " + file);
			}
			return code;
		}
		if (writeInPlace) {
			if (changed) {
				Files.writeString(file, formatted, StandardCharsets.UTF_8);
			}
			if (json) {
				out.println("{\"command\":\"format\",\"ok\":true,\"exitCode\":0,\"file\":" + jsonStr(file.toString())
						+ ",\"written\":true,\"changed\":" + changed + "}");
			} else {
				out.println((changed ? "Formatted " : "Unchanged ") + file);
			}
		} else {
			if (json) {
				out.println("{\"command\":\"format\",\"ok\":true,\"exitCode\":0,\"file\":" + jsonStr(file.toString())
						+ ",\"written\":false,\"changed\":" + changed + ",\"formatted\":" + jsonStr(formatted) + "}");
			} else {
				out.print(formatted);
			}
		}
		return EXIT_OK;
	}

	private int runTest(String[] args, boolean json, Path importPath) throws Exception {
		if (args.length != 2) {
			return usageError("test", json, "Usage: test <file.decision> [-I <dir>] [--format text|json]");
		}
		Path file = Path.of(args[1]).toAbsolutePath().normalize();
		DmnSource src = readSource(file);
		DmnModelResolver resolver = resolverFor(file, importPath);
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

	private int runInspect(String[] args, boolean json, Path importPath) throws Exception {
		if (args.length != 2) {
			return usageError("inspect", json,
					"Usage: inspect <file.decision|file.dmn|file.dmnir> [--format text|json]");
		}
		Path file = Path.of(args[1]).toAbsolutePath().normalize();
		if (file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".dmnir")) {
			DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrArtifactReader().read(Files.readAllBytes(file));
			var artifact = verified.artifact();
			var ver = artifact.getSchemaVersion();
			if (json) {
				StringBuilder sb = new StringBuilder();
				sb.append("{\"command\":\"inspect\",\"ok\":true,\"exitCode\":0,\"kind\":\"dmnir\",\"file\":")
						.append(jsonStr(file.toString())).append(",\"wireVersion\":")
						.append(jsonStr(ver.getMajor() + "." + ver.getMinor())).append(",\"semanticsVersion\":")
						.append(jsonStr(artifact.getSemanticsVersion())).append(",\"sha256\":")
						.append(jsonStr(verified.sha256())).append(",\"bytes\":")
						.append(verified.canonicalBytes().length).append(",\"requiredCapabilities\":[");
				for (int i = 0; i < artifact.getRequiredCapabilitiesCount(); i++) {
					if (i > 0) {
						sb.append(',');
					}
					sb.append(jsonStr(artifact.getRequiredCapabilities(i)));
				}
				sb.append("]}");
				out.println(sb);
			} else {
				out.println("DMNIR " + ver.getMajor() + "." + ver.getMinor() + " (" + verified.canonicalBytes().length
						+ " bytes)");
				out.println("  semantics:    " + artifact.getSemanticsVersion());
				out.println("  sha256:       " + verified.sha256());
				out.println("  capabilities: " + artifact.getRequiredCapabilitiesList());
			}
			return EXIT_OK;
		}
		DmnSource src = readSource(file);
		DmnCompilationResult compiled = new DmnCompiler().compile(src, resolverFor(file, importPath),
				DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			if (json) {
				out.println(formatCompilerDiagnosticsJson("inspect", file, compiled.diagnostics()));
			} else {
				for (var diag : compiled.diagnostics()) {
					err.println(formatDiagnosticText(diag));
				}
			}
			return EXIT_FAILURE;
		}
		DmnCompiledModel model = compiled.compiledModel().orElseThrow();
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"inspect\",\"ok\":true,\"exitCode\":0,\"kind\":\"model\",\"file\":")
					.append(jsonStr(file.toString())).append(",\"modelName\":").append(jsonStr(model.modelName()))
					.append(",\"namespace\":").append(jsonStr(model.namespace())).append(",\"inputs\":{");
			int i = 0;
			for (var e : model.inputTypes().entrySet()) {
				if (i++ > 0) {
					sb.append(',');
				}
				sb.append(jsonStr(e.getKey())).append(':').append(jsonStr(e.getValue().kind().name()));
			}
			sb.append("},\"decisions\":{");
			i = 0;
			for (var e : model.decisionTypes().entrySet()) {
				if (i++ > 0) {
					sb.append(',');
				}
				sb.append(jsonStr(e.getKey())).append(':').append(jsonStr(e.getValue().kind().name()));
			}
			sb.append("}}");
			out.println(sb);
		} else {
			out.println("Model: " + model.modelName() + " (" + model.namespace() + ")");
			out.println("  Inputs (" + model.inputTypes().size() + "):");
			model.inputTypes().forEach((k, v) -> out.println("    - " + k + ": " + v.kind()));
			out.println("  Decisions (" + model.decisionTypes().size() + "):");
			model.decisionTypes().forEach((k, v) -> out.println("    - " + k + ": " + v.kind()));
		}
		return EXIT_OK;
	}

	private int runCompile(String[] args, boolean json, Path importPath) throws Exception {
		Path file = null;
		Path outFile = null;
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--out")) {
				if (i + 1 >= args.length) {
					return usageError("compile", json, "Missing path after --out");
				}
				outFile = Path.of(args[++i]).toAbsolutePath().normalize();
			} else if (a.startsWith("--out=")) {
				outFile = Path.of(a.substring("--out=".length())).toAbsolutePath().normalize();
			} else if (a.startsWith("-")) {
				return usageError("compile", json, "Unknown option: " + a);
			} else if (file == null) {
				file = Path.of(a).toAbsolutePath().normalize();
			} else {
				return usageError("compile", json, "Usage: compile <file> --out <output.dmnir> [--format text|json]");
			}
		}
		if (file == null || outFile == null) {
			return usageError("compile", json, "Usage: compile <file> --out <output.dmnir> [--format text|json]");
		}
		DmnSource src = readSource(file);
		DmnModelResolver resolver = resolverFor(file, importPath);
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

	private int runExport(String[] args, boolean json, Path importPath) throws Exception {
		Path file = null;
		Path outDir = null;
		String versionStr = "1.6";
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--out")) {
				if (i + 1 >= args.length) {
					return usageError("export", json, "Missing directory after --out");
				}
				outDir = Path.of(args[++i]).toAbsolutePath().normalize();
			} else if (a.startsWith("--out=")) {
				outDir = Path.of(a.substring("--out=".length())).toAbsolutePath().normalize();
			} else if (a.equals("--dmn-version")) {
				if (i + 1 >= args.length) {
					return usageError("export", json, "Missing value after --dmn-version");
				}
				versionStr = args[++i];
			} else if (a.startsWith("--dmn-version=")) {
				versionStr = a.substring("--dmn-version=".length());
			} else if (a.startsWith("-")) {
				return usageError("export", json, "Unknown option: " + a);
			} else if (file == null) {
				file = Path.of(a).toAbsolutePath().normalize();
			} else {
				return usageError("export", json,
						"Usage: export <file.dmnir|file.decision> --out <outDir> [--dmn-version 1.6|1.5|1.3] [--format text|json]");
			}
		}
		if (file == null || outDir == null) {
			return usageError("export", json,
					"Usage: export <file.dmnir|file.decision> --out <outDir> [--dmn-version 1.6|1.5|1.3] [--format text|json]");
		}
		DmnVersion version = switch (versionStr) {
			case "1.6" -> DmnVersion.DMN_1_6;
			case "1.5" -> DmnVersion.DMN_1_5;
			case "1.3" -> DmnVersion.DMN_1_3;
			default -> null;
		};
		if (version == null) {
			return usageError("export", json, "Unsupported DMN version: " + versionStr + " (supported: 1.6, 1.5, 1.3)");
		}

		DmnIrArtifactReader.VerifiedArtifact verified;
		if (file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".dmnir")) {
			verified = new DmnIrArtifactReader().read(Files.readAllBytes(file));
		} else {
			DmnSource src = readSource(file);
			DmnModelResolver resolver = resolverFor(file, importPath);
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
		DmnIrProductionException irProd = findIrProductionException(e);
		if (json) {
			if (dslParse != null) {
				String sourceUri = fileArg == null
						? ""
						: Path.of(fileArg).toAbsolutePath().normalize().toUri().toString();
				out.println(formatDslDiagnosticsJson(cmd, sourceUri, dslParse.diagnostics()));
			} else if (irProd != null && !irProd.diagnostics().isEmpty()) {
				Path p = fileArg == null ? Path.of("") : Path.of(fileArg).toAbsolutePath().normalize();
				out.println(formatCompilerDiagnosticsJson(cmd, p, irProd.diagnostics()));
			} else {
				out.println("{\"command\":" + jsonStr(cmd) + ",\"ok\":false,\"exitCode\":1,\"diagnostics\":[{"
						+ "\"severity\":\"ERROR\",\"phase\":\"CLI\",\"code\":\"CLI_ERROR\",\"message\":"
						+ jsonStr(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()) + "}]}");
			}
		} else if (irProd != null && !irProd.diagnostics().isEmpty()) {
			for (var diag : irProd.diagnostics()) {
				err.println(formatDiagnosticText(diag));
			}
		} else {
			err.println("Error: " + e.getMessage());
		}
		return EXIT_FAILURE;
	}

	private static DmnIrProductionException findIrProductionException(Throwable t) {
		Throwable cur = t;
		while (cur != null) {
			if (cur instanceof DmnIrProductionException ipe) {
				return ipe;
			}
			cur = cur.getCause();
		}
		return null;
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
			appendCompilerDiagJson(sb, diagnostics.get(i));
		}
		sb.append("]}");
		return sb.toString();
	}

	private static void appendCompilerDiagJson(StringBuilder sb, DmnCompilerDiagnostic d) {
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
				Usage: dmnc <command> [options] [--format text|json]
				Commands:
				  check      <file> [--strict]                            Parse and compile model + imports
				  format     <file.decision> [--write|--check]            Format .decision canonically (or verify)
				  test       <file.decision>                              Run inline test blocks
				  synthesize <file.decision>                              Synthesize minimal witness test scenarios
				  inspect    <file.decision|file.dmn|file.dmnir>          Inspect model schema or DMNIR metadata/SHA-256
				  compile    <file> --out <model.dmnir>                   Compile to portable .dmnir artifact
				  export     <file.dmnir|file.decision> --out <dir> [--dmn-version 1.6|1.5|1.3]
				                                                          Export conforming DMN XML (default 1.6)
				Options:
				  --format text|json                                      Output format (default: text)
				  -I, --import-path <dir>                                 Override base directory for model imports
				  -V, --version                                           Print CLI version
				  -h, --help                                              Show this help
				""");
	}
}
