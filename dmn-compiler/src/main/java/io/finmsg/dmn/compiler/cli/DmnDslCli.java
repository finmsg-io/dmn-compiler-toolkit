package io.finmsg.dmn.compiler.cli;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.diff.DmnPolicyDiff;
import io.finmsg.dmn.compiler.diff.SimpleJsonParser;
import io.finmsg.dmn.compiler.dmnir.DmnIrProductionException;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarDmnExporter;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarProducer;
import io.finmsg.dmn.compiler.fixture.DmnAffectedTestSelector;
import io.finmsg.dmn.compiler.fixture.DmnBuildProfile;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher;
import io.finmsg.dmn.compiler.fixture.DmnEvidenceReport;
import io.finmsg.dmn.compiler.fixture.DmnFixture;
import io.finmsg.dmn.compiler.fixture.DmnFixtureException;
import io.finmsg.dmn.compiler.fixture.DmnFixtureLoader;
import io.finmsg.dmn.compiler.fixture.DmnLoadGenerator;
import io.finmsg.dmn.compiler.fixture.DmnModelLinter;
import io.finmsg.dmn.compiler.fixture.DmnOutcomeStatus;
import io.finmsg.dmn.compiler.fixture.DmnPayloadSanitizer;
import io.finmsg.dmn.compiler.fixture.DmnPrReviewCard;
import io.finmsg.dmn.compiler.fixture.DmnProjectScaffolder;
import io.finmsg.dmn.compiler.fixture.DmnReplayBundle;
import io.finmsg.dmn.compiler.fixture.DmnValueCodec;
import io.finmsg.dmn.compiler.importer.DmnKqlImporter;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import io.finmsg.dmn.frontend.dsl.DmnDslDiagnostic;
import io.finmsg.dmn.frontend.dsl.DmnDslParseException;
import io.finmsg.dmn.frontend.dsl.DmnDslReader;
import io.finmsg.dmn.frontend.dsl.SourceSpan;
import io.finmsg.dmn.frontend.xml.dmn.DmnVersion;
import io.finmsg.dmn.ir.spi.DmnTargetArtifactProvider;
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
 * Exit codes ({@code dmn.outcome/1}):
 * <ul>
 * <li>{@code 0}: success ({@link DmnOutcomeStatus#OK})</li>
 * <li>{@code 1}: regression, test, format check, or runtime evaluation failure
 * ({@link DmnOutcomeStatus#REGRESSION_OR_TEST_FAILURE})</li>
 * <li>{@code 2}: parse, semantic, or compile error
 * ({@link DmnOutcomeStatus#COMPILE_ERROR})</li>
 * <li>{@code 3}: malformed fixture/dataset or CLI usage/argument error
 * ({@link DmnOutcomeStatus#MALFORMED_FIXTURE_OR_USAGE})</li>
 * <li>{@code 4}: target capability unsupported
 * ({@link DmnOutcomeStatus#TARGET_UNSUPPORTED})</li>
 * </ul>
 */
public final class DmnDslCli {

	public static final int EXIT_OK = DmnOutcomeStatus.OK.exitCode();
	public static final int EXIT_FAILURE = DmnOutcomeStatus.REGRESSION_OR_TEST_FAILURE.exitCode();
	public static final int EXIT_COMPILE_ERROR = DmnOutcomeStatus.COMPILE_ERROR.exitCode();
	public static final int EXIT_USAGE = DmnOutcomeStatus.MALFORMED_FIXTURE_OR_USAGE.exitCode();
	public static final int EXIT_TARGET_UNSUPPORTED = DmnOutcomeStatus.TARGET_UNSUPPORTED.exitCode();

	public static final String CLI_VERSION = "1.7.0";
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
		boolean prMd = false;
		boolean showVersion = false;
		boolean showHelp = false;
		Path importPath = null;
		List<String> positional = new ArrayList<>();
		for (int i = 0; i < args.length; i++) {
			String arg = args[i];
			if (arg.equals("--format")) {
				if (i + 1 >= args.length) {
					return usageError(args[0], false, "Missing value for --format (supported: text, json, pr-md)");
				}
				String mode = args[++i];
				if (mode.equals("json")) {
					json = true;
					prMd = false;
				} else if (mode.equals("text")) {
					json = false;
					prMd = false;
				} else if (mode.equals("pr-md")) {
					json = false;
					prMd = true;
				} else {
					return usageError(args[0], false,
							"Unsupported --format value: " + mode + " (supported: text, json, pr-md)");
				}
			} else if (arg.startsWith("--format=")) {
				String mode = arg.substring("--format=".length());
				if (mode.equals("json")) {
					json = true;
					prMd = false;
				} else if (mode.equals("text")) {
					json = false;
					prMd = false;
				} else if (mode.equals("pr-md")) {
					json = false;
					prMd = true;
				} else {
					return usageError(args[0], false,
							"Unsupported --format value: " + mode + " (supported: text, json, pr-md)");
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
			} else if (arg.equals("--next-step")) {
				// Hints are emitted by default on failures; accept explicit flag.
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
				case "eval" -> runEval(cleanArgs, json, importPath);
				case "diff" -> runDiff(cleanArgs, json, prMd, importPath);
				case "sanitize" -> runSanitize(cleanArgs, json, importPath);
				case "init" -> runInit(cleanArgs, json);
				case "doctor" -> runDoctor(cleanArgs, json);
				case "lint" -> runLint(cleanArgs, json);
				case "build" -> runBuild(cleanArgs, json);
				case "watch" -> runWatch(cleanArgs, json, importPath);
				case "counterfactual" -> runCounterfactual(cleanArgs, json, importPath);
				case "compile" -> runCompile(cleanArgs, json, importPath);
				case "export" -> runExport(cleanArgs, json, importPath);
				case "loadgen" -> runLoadGen(cleanArgs, json, importPath);
				case "import" -> runImport(cleanArgs, json);
				default -> {
					if (json) {
						out.println("{\"command\":" + jsonStr(cmd) + ",\"ok\":false,\"exitCode\":" + EXIT_USAGE
								+ ",\"outcomeSchema\":" + jsonStr(DmnOutcomeStatus.SCHEMA_VERSION) + ",\"outcome\":"
								+ jsonStr(DmnOutcomeStatus.MALFORMED_FIXTURE_OR_USAGE.code()) + ",\"error\":"
								+ jsonStr("Unknown command: " + cmd) + ",\"nextStep\":\"dmnc --help\"}");
					} else {
						err.println("Unknown command: " + cmd);
						err.println("Next step: dmnc --help");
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
			String nextStep = "dmnc check " + file + " --format json";
			if (json) {
				out.println(formatCompilerDiagnosticsJson("check", file, result.diagnostics(), nextStep));
			} else {
				for (var diag : result.diagnostics()) {
					err.println(formatDiagnosticText(diag));
				}
				err.println("Next step: " + nextStep);
			}
			return EXIT_COMPILE_ERROR;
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
		Path file = null;
		Set<String> affectedDecisions = new LinkedHashSet<>();
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--affected") && i + 1 < args.length) {
				for (String part : args[++i].split(",")) {
					if (!part.isBlank()) {
						affectedDecisions.add(part.trim());
					}
				}
			} else if (a.startsWith("--affected=")) {
				for (String part : a.substring("--affected=".length()).split(",")) {
					if (!part.isBlank()) {
						affectedDecisions.add(part.trim());
					}
				}
			} else if (file == null && !a.startsWith("-")) {
				file = Path.of(a).toAbsolutePath().normalize();
			} else {
				return usageError("test", json,
						"Usage: test <file.decision> [--affected <dec1,dec2>] [-I <dir>] [--format text|json]");
			}
		}
		if (file == null) {
			return usageError("test", json,
					"Usage: test <file.decision> [--affected <dec1,dec2>] [-I <dir>] [--format text|json]");
		}
		DmnAffectedTestSelector.Selection selection = null;
		if (!affectedDecisions.isEmpty()) {
			selection = DmnAffectedTestSelector.select(Files.readString(file, StandardCharsets.UTF_8),
					affectedDecisions);
		}
		DmnSource src = readSource(file);
		DmnModelResolver resolver = resolverFor(file, importPath);
		DmnDslTestRunner.TestReport fullReport = new DmnDslTestRunner().run(src, resolver);
		DmnDslTestRunner.TestReport report = fullReport;
		if (selection != null && !selection.fallbackToFullRun()) {
			Set<String> keep = new HashSet<>(selection.selectedTestNames());
			List<DmnDslTestRunner.CaseResult> filtered = fullReport.results().stream()
					.filter(r -> keep.contains(r.testName())).toList();
			int passed = (int) filtered.stream().filter(DmnDslTestRunner.CaseResult::passed).count();
			int failed = filtered.size() - passed;
			report = new DmnDslTestRunner.TestReport(filtered.size(), passed, failed, filtered);
		}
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
			String nextStep = "dmnc check " + file + " --format json";
			if (json) {
				out.println(formatCompilerDiagnosticsJson("inspect", file, compiled.diagnostics(), nextStep));
			} else {
				for (var diag : compiled.diagnostics()) {
					err.println(formatDiagnosticText(diag));
				}
				err.println("Next step: " + nextStep);
			}
			return EXIT_COMPILE_ERROR;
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
		String target = "dmnir";
		String mode = null;
		String inputTable = null;
		String functionName = null;
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--out")) {
				if (i + 1 >= args.length) {
					return usageError("compile", json, "Missing path after --out");
				}
				outFile = Path.of(args[++i]).toAbsolutePath().normalize();
			} else if (a.startsWith("--out=")) {
				outFile = Path.of(a.substring("--out=".length())).toAbsolutePath().normalize();
			} else if (a.equals("--target")) {
				if (i + 1 >= args.length) {
					return usageError("compile", json, "Missing value after --target");
				}
				target = args[++i].trim().toLowerCase(Locale.ROOT);
			} else if (a.startsWith("--target=")) {
				target = a.substring("--target=".length()).trim().toLowerCase(Locale.ROOT);
			} else if (a.equals("--mode")) {
				if (i + 1 >= args.length) {
					return usageError("compile", json, "Missing value after --mode");
				}
				mode = args[++i].trim();
			} else if (a.startsWith("--mode=")) {
				mode = a.substring("--mode=".length()).trim();
			} else if (a.equals("--input-table")) {
				if (i + 1 >= args.length) {
					return usageError("compile", json, "Missing value after --input-table");
				}
				inputTable = args[++i].trim();
			} else if (a.startsWith("--input-table=")) {
				inputTable = a.substring("--input-table=".length()).trim();
			} else if (a.equals("--function-name")) {
				if (i + 1 >= args.length) {
					return usageError("compile", json, "Missing value after --function-name");
				}
				functionName = args[++i].trim();
			} else if (a.startsWith("--function-name=")) {
				functionName = a.substring("--function-name=".length()).trim();
			} else if (a.startsWith("-")) {
				return usageError("compile", json, "Unknown option: " + a);
			} else if (file == null) {
				file = Path.of(a).toAbsolutePath().normalize();
			} else {
				return usageError("compile", json,
						"Usage: compile <file> --out <output> [--target dmnir|kql] [--format text|json]");
			}
		}
		if (file == null || outFile == null) {
			return usageError("compile", json,
					"Usage: compile <file> --out <output> [--target dmnir|kql] [--format text|json]");
		}
		DmnSource src = readSource(file);
		DmnModelResolver resolver = resolverFor(file, importPath);
		if ("dmnir".equals(target)) {
			DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrScalarProducer().produce(src, resolver);
			byte[] bytes = verified.canonicalBytes();
			if (outFile.getParent() != null) {
				Files.createDirectories(outFile.getParent());
			}
			Files.write(outFile, bytes);
			if (json) {
				out.println(
						"{\"command\":\"compile\",\"ok\":true,\"exitCode\":0,\"output\":" + jsonStr(outFile.toString())
								+ ",\"bytes\":" + bytes.length + ",\"sha256\":" + jsonStr(verified.sha256()) + "}");
			} else {
				out.println("Compiled " + file.getFileName() + " -> " + outFile + " (" + bytes.length + " bytes)");
			}
			return EXIT_OK;
		}
		DmnTargetArtifactProvider provider = findTargetProvider(target);
		if (provider == null) {
			throw new UnsupportedOperationException("No target artifact provider registered for target '" + target
					+ "' (ensure io.finmsg.dmn:dmn-generator-" + target + " is on the classpath).");
		}
		DmnCompilationResult compiled = new DmnCompiler().compile(src, resolver, DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			String nextStep = "Fix the reported compile diagnostic(s) and re-run 'dmnc compile'.";
			if (json) {
				out.println(formatCompilerDiagnosticsJson("compile", file, compiled.diagnostics(), nextStep));
			} else {
				for (var diag : compiled.diagnostics()) {
					err.println(formatDiagnosticText(diag));
				}
			}
			return EXIT_COMPILE_ERROR;
		}
		DmnCompiledModel model = compiled.compiledModel().orElseThrow();
		Map<Integer, String> slotNames = new LinkedHashMap<>();
		model.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
		model.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));
		Map<String, String> targetOpts = new LinkedHashMap<>();
		if (mode != null) {
			targetOpts.put("mode", mode);
		}
		if (inputTable != null) {
			targetOpts.put("inputTable", inputTable);
		}
		if (functionName != null) {
			targetOpts.put("functionName", functionName);
		}
		if (model.modelName() != null && !model.modelName().isBlank()) {
			targetOpts.put("modelName", model.modelName());
		}
		if (model.namespace() != null && !model.namespace().isBlank()) {
			targetOpts.put("modelNamespace", model.namespace());
		}
		try {
			DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrScalarProducer().produce(src, resolver);
			targetOpts.put("dmnirSha256", verified.sha256());
		} catch (Exception ignored) {
			// Optional governance metadata when DMNIR scalar profile applies
		}
		String generated = provider.generateArtifact(model.optimizedModel(), slotNames, targetOpts);
		byte[] bytes = generated.getBytes(StandardCharsets.UTF_8);
		if (outFile.getParent() != null) {
			Files.createDirectories(outFile.getParent());
		}
		Files.write(outFile, bytes);
		if (json) {
			out.println("{\"command\":\"compile\",\"ok\":true,\"exitCode\":0,\"target\":" + jsonStr(target)
					+ ",\"output\":" + jsonStr(outFile.toString()) + ",\"bytes\":" + bytes.length + "}");
		} else {
			out.println("Compiled " + file.getFileName() + " (" + target + ") -> " + outFile + " (" + bytes.length
					+ " bytes)");
		}
		return EXIT_OK;
	}

	private static DmnTargetArtifactProvider findTargetProvider(String target) {
		for (DmnTargetArtifactProvider provider : ServiceLoader.load(DmnTargetArtifactProvider.class)) {
			if (target.equalsIgnoreCase(provider.targetId())) {
				return provider;
			}
		}
		return null;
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
		return usageError(cmd, json, message, "dmnc " + cmd + " --help");
	}

	private int usageError(String cmd, boolean json, String message, String nextStep) {
		if (json) {
			out.println("{\"command\":" + jsonStr(cmd) + ",\"ok\":false,\"exitCode\":" + EXIT_USAGE
					+ ",\"outcomeSchema\":" + jsonStr(DmnOutcomeStatus.SCHEMA_VERSION) + ",\"outcome\":"
					+ jsonStr(DmnOutcomeStatus.MALFORMED_FIXTURE_OR_USAGE.code()) + ",\"error\":" + jsonStr(message)
					+ ",\"nextStep\":" + jsonStr(nextStep) + "}");
		} else {
			err.println(message);
			if (nextStep != null && !nextStep.isBlank()) {
				err.println("Next step: " + nextStep);
			}
		}
		return EXIT_USAGE;
	}

	private int fixtureError(String cmd, boolean json, DmnFixtureException fe, String nextStep) {
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":").append(jsonStr(cmd)).append(",\"ok\":false,\"exitCode\":").append(EXIT_USAGE)
					.append(",\"outcomeSchema\":").append(jsonStr(DmnOutcomeStatus.SCHEMA_VERSION))
					.append(",\"outcome\":").append(jsonStr(DmnOutcomeStatus.MALFORMED_FIXTURE_OR_USAGE.code()))
					.append(",\"error\":").append(jsonStr(fe.getMessage())).append(",\"fixtureError\":{\"file\":")
					.append(jsonStr(fe.file()));
			fe.recordIndex().ifPresent(idx -> sb.append(",\"recordIndex\":").append(idx));
			sb.append(",\"fieldPath\":").append(jsonStr(fe.fieldPath())).append("},\"nextStep\":")
					.append(jsonStr(nextStep)).append('}');
			out.println(sb);
		} else {
			err.println(fe.getMessage());
			if (nextStep != null && !nextStep.isBlank()) {
				err.println("Next step: " + nextStep);
			}
		}
		return EXIT_USAGE;
	}

	private int failureFromException(String cmd, String fileArg, boolean json, Exception e) {
		if (e instanceof DmnFixtureException fe) {
			return fixtureError(cmd, json, fe, "Validate fixture against docs/assets/fixture-v1.schema.json");
		}
		DmnDslParseException dslParse = findDslParseException(e);
		DmnIrProductionException irProd = findIrProductionException(e);
		if (dslParse != null) {
			String nextStep = fileArg != null ? "dmnc check " + fileArg + " --format json" : "dmnc --help";
			if (json) {
				String sourceUri = fileArg == null
						? ""
						: Path.of(fileArg).toAbsolutePath().normalize().toUri().toString();
				out.println(formatDslDiagnosticsJson(cmd, sourceUri, dslParse.diagnostics(), nextStep));
			} else {
				err.println("Error: " + dslParse.getMessage());
				err.println("Next step: " + nextStep);
			}
			return EXIT_COMPILE_ERROR;
		}
		if (irProd != null && !irProd.diagnostics().isEmpty()) {
			String nextStep = fileArg != null ? "dmnc check " + fileArg + " --format json" : "dmnc --help";
			if (json) {
				Path p = fileArg == null ? Path.of("") : Path.of(fileArg).toAbsolutePath().normalize();
				out.println(formatCompilerDiagnosticsJson(cmd, p, irProd.diagnostics(), nextStep));
			} else {
				for (var diag : irProd.diagnostics()) {
					err.println(formatDiagnosticText(diag));
				}
				err.println("Next step: " + nextStep);
			}
			return EXIT_COMPILE_ERROR;
		}
		if (e instanceof UnsupportedOperationException) {
			String nextStep = "Check target capability matrix in docs/architecture/backend-parity-matrix.md";
			if (json) {
				out.println("{\"command\":" + jsonStr(cmd) + ",\"ok\":false,\"exitCode\":" + EXIT_TARGET_UNSUPPORTED
						+ ",\"outcomeSchema\":" + jsonStr(DmnOutcomeStatus.SCHEMA_VERSION) + ",\"outcome\":"
						+ jsonStr(DmnOutcomeStatus.TARGET_UNSUPPORTED.code()) + ",\"error\":"
						+ jsonStr(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())
						+ ",\"nextStep\":" + jsonStr(nextStep) + "}");
			} else {
				err.println("Unsupported target capability: " + e.getMessage());
				err.println("Next step: " + nextStep);
			}
			return EXIT_TARGET_UNSUPPORTED;
		}
		String nextStep = fileArg != null ? "dmnc check " + fileArg : "dmnc --help";
		if (json) {
			out.println("{\"command\":" + jsonStr(cmd) + ",\"ok\":false,\"exitCode\":" + EXIT_FAILURE
					+ ",\"outcomeSchema\":" + jsonStr(DmnOutcomeStatus.SCHEMA_VERSION) + ",\"outcome\":"
					+ jsonStr(DmnOutcomeStatus.REGRESSION_OR_TEST_FAILURE.code()) + ",\"diagnostics\":[{"
					+ "\"severity\":\"ERROR\",\"phase\":\"CLI\",\"code\":\"CLI_ERROR\",\"message\":"
					+ jsonStr(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())
					+ "}],\"nextStep\":" + jsonStr(nextStep) + "}");
		} else {
			err.println("Error: " + e.getMessage());
			err.println("Next step: " + nextStep);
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

	private static String formatCompilerDiagnosticsJson(String cmd, Path file, List<DmnCompilerDiagnostic> diagnostics,
			String nextStep) {
		StringBuilder sb = new StringBuilder();
		sb.append("{\"command\":").append(jsonStr(cmd)).append(",\"ok\":false,\"exitCode\":").append(EXIT_COMPILE_ERROR)
				.append(",\"outcomeSchema\":").append(jsonStr(DmnOutcomeStatus.SCHEMA_VERSION)).append(",\"outcome\":")
				.append(jsonStr(DmnOutcomeStatus.COMPILE_ERROR.code())).append(",\"file\":")
				.append(jsonStr(file.toString())).append(",\"diagnostics\":[");
		for (int i = 0; i < diagnostics.size(); i++) {
			if (i > 0) {
				sb.append(',');
			}
			appendCompilerDiagJson(sb, diagnostics.get(i));
		}
		sb.append("],\"nextStep\":").append(jsonStr(nextStep)).append("}");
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

	private static String formatDslDiagnosticsJson(String cmd, String sourceUri, List<DmnDslDiagnostic> diagnostics,
			String nextStep) {
		StringBuilder sb = new StringBuilder();
		sb.append("{\"command\":").append(jsonStr(cmd)).append(",\"ok\":false,\"exitCode\":").append(EXIT_COMPILE_ERROR)
				.append(",\"outcomeSchema\":").append(jsonStr(DmnOutcomeStatus.SCHEMA_VERSION)).append(",\"outcome\":")
				.append(jsonStr(DmnOutcomeStatus.COMPILE_ERROR.code())).append(",\"diagnostics\":[");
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
		sb.append("],\"nextStep\":").append(jsonStr(nextStep)).append("}");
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

	@SuppressWarnings("unchecked")
	private int runEval(String[] args, boolean json, Path importPath) throws Exception {
		if (args.length < 2) {
			return usageError("eval", json, "Usage: dmnc eval <file> --input <json|@file> [--trace]");
		}
		Path file = null;
		String inputSpec = null;
		boolean trace = false;
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--trace")) {
				trace = true;
			} else if (a.equals("--input")) {
				if (i + 1 >= args.length) {
					return usageError("eval", json, "Missing value after --input");
				}
				inputSpec = args[++i];
			} else if (a.startsWith("--input=")) {
				inputSpec = a.substring("--input=".length());
			} else if (file == null) {
				file = Path.of(a).toAbsolutePath().normalize();
			} else {
				return usageError("eval", json, "Unexpected argument: " + a);
			}
		}
		if (file == null) {
			return usageError("eval", json, "Usage: dmnc eval <file> --input <json|@file> [--trace]");
		}
		String rawJson = "{}";
		if (inputSpec != null) {
			rawJson = inputSpec.startsWith("@")
					? Files.readString(Path.of(inputSpec.substring(1)), StandardCharsets.UTF_8)
					: inputSpec;
		}
		Object parsed;
		try {
			parsed = SimpleJsonParser.parse(rawJson);
		} catch (RuntimeException ex) {
			return usageError("eval", json, "Malformed --input JSON: " + ex.getMessage(),
					"dmnc eval " + file + " --input '{\"Key\":1}' --trace");
		}
		if (!(parsed instanceof Map<?, ?> rawMap)) {
			return usageError("eval", json, "--input must be a JSON object",
					"dmnc eval " + file + " --input '{\"Key\":1}' --trace");
		}
		Map<String, Object> inputs = (Map<String, Object>) DmnValueCodec.decode(rawMap, "$");

		Path baseDir = importPath != null ? importPath : file.getParent();
		DmnCompilationResult compiled = new DmnCompiler().compile(readSource(file),
				new FilesystemDmnModelResolver(baseDir), DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			String nextStep = "dmnc check " + file + " --format json";
			if (json) {
				out.println(formatCompilerDiagnosticsJson("eval", file, compiled.diagnostics(), nextStep));
			} else {
				compiled.diagnostics().forEach(d -> err.println(d.message()));
				err.println("Next step: " + nextStep);
			}
			return EXIT_COMPILE_ERROR;
		}
		DmnCompiledModel model = compiled.compiledModel().orElseThrow();
		DmnNamedTracedResult traced = trace ? model.evaluateWithTrace(inputs) : null;
		Map<String, Object> outputs = new LinkedHashMap<>();
		if (traced != null) {
			outputs.putAll(traced.outputs());
		} else {
			for (String name : model.decisionSlots().keySet()) {
				outputs.put(name, model.evaluateDecision(name, inputs));
			}
		}
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"eval\",\"ok\":true,\"exitCode\":0,\"results\":");
			appendJsonValue(sb, outputs);
			if (traced != null) {
				sb.append(",\"trace\":[");
				for (int i = 0; i < traced.decisions().size(); i++) {
					if (i > 0)
						sb.append(',');
					DmnNamedDecisionTrace dt = traced.decisions().get(i);
					sb.append("{\"decision\":").append(jsonStr(dt.decisionName())).append(",\"decisionId\":")
							.append(dt.decisionId()).append(",\"overridden\":").append(dt.overridden())
							.append(",\"result\":");
					appendJsonValue(sb, dt.result());
					sb.append(",\"evaluatedDependencies\":");
					appendJsonValue(sb, dt.evaluatedDependencies());
					dt.hitPolicy().ifPresent(hp -> sb.append(",\"hitPolicy\":").append(jsonStr(hp.name())));
					sb.append(",\"matchedRuleIds\":").append(dt.matchedRuleIds()).append(",\"selectedRuleIds\":")
							.append(dt.selectedRuleIds()).append(",\"usedDefaultOutput\":")
							.append(dt.usedDefaultOutput()).append('}');
				}
				sb.append(']');
			}
			sb.append('}');
			out.println(sb);
		} else {
			outputs.forEach((k, v) -> out.println(k + " = " + v));
			if (traced != null) {
				out.println("--- Trace ---");
				for (DmnNamedDecisionTrace dt : traced.decisions()) {
					out.println("  " + dt.decisionName() + " (id=" + dt.decisionId() + "): result=" + dt.result()
							+ ", deps=" + dt.evaluatedDependencies() + ", matched=" + dt.matchedRuleIds()
							+ ", selected=" + dt.selectedRuleIds());
				}
			}
		}
		return EXIT_OK;
	}

	@SuppressWarnings("unchecked")
	private int runDiff(String[] args, boolean json, boolean prMd, Path importPath) throws Exception {
		Path baselineFile = null;
		Path candidateFile = null;
		Path datasetFile = null;
		Path evidenceFile = null;
		Path bundleOutFile = null;
		boolean failOnOutputChange = false;
		boolean failOnTraceChange = false;
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--dataset")) {
				if (i + 1 >= args.length) {
					return usageError("diff", json, "Missing path after --dataset");
				}
				datasetFile = Path.of(args[++i]).toAbsolutePath().normalize();
			} else if (a.startsWith("--dataset=")) {
				datasetFile = Path.of(a.substring("--dataset=".length())).toAbsolutePath().normalize();
			} else if (a.equals("--evidence")) {
				if (i + 1 >= args.length) {
					return usageError("diff", json, "Missing path after --evidence");
				}
				evidenceFile = Path.of(args[++i]).toAbsolutePath().normalize();
			} else if (a.startsWith("--evidence=")) {
				evidenceFile = Path.of(a.substring("--evidence=".length())).toAbsolutePath().normalize();
			} else if (a.equals("--bundle-out")) {
				if (i + 1 >= args.length) {
					return usageError("diff", json, "Missing path after --bundle-out");
				}
				bundleOutFile = Path.of(args[++i]).toAbsolutePath().normalize();
			} else if (a.startsWith("--bundle-out=")) {
				bundleOutFile = Path.of(a.substring("--bundle-out=".length())).toAbsolutePath().normalize();
			} else if (a.equals("--fail-on-output-change")) {
				failOnOutputChange = true;
			} else if (a.equals("--fail-on-trace-change")) {
				failOnTraceChange = true;
			} else if (baselineFile == null) {
				baselineFile = Path.of(a).toAbsolutePath().normalize();
			} else if (candidateFile == null) {
				candidateFile = Path.of(a).toAbsolutePath().normalize();
			} else {
				return usageError("diff", json, "Unexpected argument: " + a);
			}
		}
		if (baselineFile == null || candidateFile == null || datasetFile == null) {
			return usageError("diff", json,
					"Usage: dmnc diff <baseline> <candidate> --dataset <dataset.json> [--format text|json|pr-md] [--evidence <file>] [--bundle-out <file>] [--fail-on-output-change] [--fail-on-trace-change]");
		}
		String baseRaw = Files.readString(baselineFile, StandardCharsets.UTF_8);
		String candRaw = Files.readString(candidateFile, StandardCharsets.UTF_8);
		String fixtureRaw = Files.readString(datasetFile, StandardCharsets.UTF_8);
		String baseSha = DmnPrReviewCard.sha256Hex(baseRaw);
		String candSha = DmnPrReviewCard.sha256Hex(candRaw);
		String fixtureSha = DmnPrReviewCard.sha256Hex(fixtureRaw);

		DmnCompiler compiler = new DmnCompiler();
		DmnCompilationResult baseComp = compiler.compile(readSource(baselineFile),
				new FilesystemDmnModelResolver(importPath != null ? importPath : baselineFile.getParent()),
				DmnCompilerOptions.optimized());
		if (!baseComp.isSuccess()) {
			String nextStep = "dmnc check " + baselineFile + " --format json";
			if (json) {
				out.println(formatCompilerDiagnosticsJson("diff", baselineFile, baseComp.diagnostics(), nextStep));
			} else {
				err.println("Baseline compilation failed:");
				baseComp.diagnostics().forEach(d -> err.println("  " + d.message()));
				err.println("Next step: " + nextStep);
			}
			return EXIT_COMPILE_ERROR;
		}
		DmnCompilationResult candComp = compiler.compile(readSource(candidateFile),
				new FilesystemDmnModelResolver(importPath != null ? importPath : candidateFile.getParent()),
				DmnCompilerOptions.optimized());
		if (!candComp.isSuccess()) {
			String nextStep = "dmnc check " + candidateFile + " --format json";
			if (json) {
				out.println(formatCompilerDiagnosticsJson("diff", candidateFile, candComp.diagnostics(), nextStep));
			} else {
				err.println("Candidate compilation failed:");
				candComp.diagnostics().forEach(d -> err.println("  " + d.message()));
				err.println("Next step: " + nextStep);
			}
			return EXIT_COMPILE_ERROR;
		}

		DmnFixture fixture;
		try {
			fixture = DmnFixtureLoader.parse(fixtureRaw, datasetFile.toString());
		} catch (DmnFixtureException fe) {
			return fixtureError("diff", json, fe,
					"Fix " + fe.fieldPath() + " in " + datasetFile.getFileName() + " and re-run dmnc diff");
		}
		List<DmnPolicyDiff.ReplayCase> cases = fixture.toReplayCases();

		DmnPolicyDiff.Report report = DmnPolicyDiff.compare(baseComp.compiledModel().orElseThrow(),
				candComp.compiledModel().orElseThrow(), cases);

		boolean gateFailed = report.errorCases() > 0 || (failOnOutputChange && report.outputChangedCases() > 0)
				|| (failOnTraceChange && report.traceChangedOnlyCases() > 0);
		int exitCode = gateFailed ? EXIT_FAILURE : EXIT_OK;
		boolean ok = exitCode == EXIT_OK;

		if (evidenceFile != null) {
			if (evidenceFile.getParent() != null) {
				Files.createDirectories(evidenceFile.getParent());
			}
			String policyLabel = (failOnOutputChange ? "fail-on-output-change" : "allow-output-change")
					+ (failOnTraceChange ? "+fail-on-trace-change" : "");
			Map<String, Object> ev = DmnEvidenceReport.build(CLI_VERSION, baselineFile.getFileName().toString(),
					baseSha, candidateFile.getFileName().toString(), candSha, datasetFile.getFileName().toString(),
					fixtureSha, report, ok, policyLabel);
			Files.writeString(evidenceFile, DmnEvidenceReport.toJson(ev) + "\n", StandardCharsets.UTF_8);
		}
		if (bundleOutFile != null) {
			if (bundleOutFile.getParent() != null) {
				Files.createDirectories(bundleOutFile.getParent());
			}
			String bundleJson = DmnReplayBundle.createJson(CLI_VERSION, baselineFile.getFileName().toString(), baseRaw,
					candidateFile.getFileName().toString(), candRaw, fixtureRaw, report);
			Files.writeString(bundleOutFile, bundleJson + "\n", StandardCharsets.UTF_8);
		}

		if (prMd) {
			out.print(DmnPrReviewCard.render(baselineFile.getFileName().toString(), baseSha,
					candidateFile.getFileName().toString(), candSha, datasetFile.getFileName().toString(), fixtureSha,
					report));
			return exitCode;
		}

		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"diff\",\"ok\":").append(ok).append(",\"exitCode\":").append(exitCode)
					.append(",\"outcomeSchema\":").append(jsonStr(DmnOutcomeStatus.SCHEMA_VERSION))
					.append(",\"outcome\":")
					.append(jsonStr(
							ok ? DmnOutcomeStatus.OK.code() : DmnOutcomeStatus.REGRESSION_OR_TEST_FAILURE.code()))
					.append(",\"fixtureSchema\":").append(jsonStr(fixture.schemaVersion())).append(",\"totalCases\":")
					.append(report.totalCases()).append(",\"unchangedCases\":").append(report.unchangedCases())
					.append(",\"outputChangedCases\":").append(report.outputChangedCases())
					.append(",\"traceChangedOnlyCases\":").append(report.traceChangedOnlyCases())
					.append(",\"errorCases\":").append(report.errorCases()).append(",\"scopeDisclaimer\":")
					.append(jsonStr(report.scopeDisclaimer())).append(",\"cases\":[");
			for (int i = 0; i < report.cases().size(); i++) {
				if (i > 0)
					sb.append(',');
				DmnPolicyDiff.CaseResult cr = report.cases().get(i);
				sb.append("{\"caseId\":").append(jsonStr(cr.caseId())).append(",\"status\":")
						.append(jsonStr(cr.status().name()));
				cr.baselineError().ifPresent(e -> sb.append(",\"baselineError\":").append(jsonStr(e)));
				cr.candidateError().ifPresent(e -> sb.append(",\"candidateError\":").append(jsonStr(e)));
				sb.append(",\"deltas\":[");
				for (int j = 0; j < cr.decisionDeltas().size(); j++) {
					if (j > 0)
						sb.append(',');
					DmnPolicyDiff.DecisionDelta d = cr.decisionDeltas().get(j);
					sb.append("{\"decision\":").append(jsonStr(d.decisionName())).append(",\"baselineValue\":");
					appendJsonValue(sb, d.baselineValue());
					sb.append(",\"candidateValue\":");
					appendJsonValue(sb, d.candidateValue());
					sb.append(",\"outputChanged\":").append(d.outputChanged()).append(",\"traceChanged\":")
							.append(d.traceChanged()).append(",\"baselineMatchedRules\":")
							.append(d.baselineMatchedRules()).append(",\"candidateMatchedRules\":")
							.append(d.candidateMatchedRules()).append(",\"baselineSelectedRules\":")
							.append(d.baselineSelectedRules()).append(",\"candidateSelectedRules\":")
							.append(d.candidateSelectedRules()).append(",\"baselineDependencies\":");
					appendJsonValue(sb, d.baselineDependencies());
					sb.append(",\"candidateDependencies\":");
					appendJsonValue(sb, d.candidateDependencies());
					sb.append('}');
				}
				sb.append("]}");
			}
			sb.append("]}");
			out.println(sb);
		} else {
			out.println("Policy Replay Diff: total=" + report.totalCases() + ", unchanged=" + report.unchangedCases()
					+ ", outputChanged=" + report.outputChangedCases() + ", traceChangedOnly="
					+ report.traceChangedOnlyCases() + ", errors=" + report.errorCases());
			out.println("Scope: " + report.scopeDisclaimer());
			for (DmnPolicyDiff.CaseResult cr : report.cases()) {
				out.println("  [" + cr.status() + "] " + cr.caseId());
				for (DmnPolicyDiff.DecisionDelta d : cr.decisionDeltas()) {
					out.println("    - " + d.decisionName() + ": " + d.baselineValue() + " -> " + d.candidateValue()
							+ " (selected " + d.baselineSelectedRules() + " -> " + d.candidateSelectedRules()
							+ ", deps " + d.baselineDependencies() + " -> " + d.candidateDependencies() + ")");
				}
			}
		}
		return exitCode;
	}

	private int runSanitize(String[] args, boolean json, Path importPath) throws Exception {
		Path payloadFile = null;
		Path modelFile = null;
		Path outFile = null;
		String caseId = "sanitized-case-1";
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--model") && i + 1 < args.length) {
				modelFile = Path.of(args[++i]).toAbsolutePath().normalize();
			} else if (a.startsWith("--model=")) {
				modelFile = Path.of(a.substring("--model=".length())).toAbsolutePath().normalize();
			} else if (a.equals("--out") && i + 1 < args.length) {
				outFile = Path.of(args[++i]).toAbsolutePath().normalize();
			} else if (a.startsWith("--out=")) {
				outFile = Path.of(a.substring("--out=".length())).toAbsolutePath().normalize();
			} else if (a.equals("--case-id") && i + 1 < args.length) {
				caseId = args[++i];
			} else if (a.startsWith("--case-id=")) {
				caseId = a.substring("--case-id=".length());
			} else if (payloadFile == null && !a.startsWith("-")) {
				payloadFile = Path.of(a).toAbsolutePath().normalize();
			} else {
				return usageError("sanitize", json,
						"Usage: dmnc sanitize <payload.json> [--model <file>] [--case-id <id>] [--out <fixture.json>]");
			}
		}
		if (payloadFile == null) {
			return usageError("sanitize", json,
					"Usage: dmnc sanitize <payload.json> [--model <file>] [--case-id <id>] [--out <fixture.json>]");
		}
		DmnCompiledModel compiledModel = null;
		if (modelFile != null) {
			DmnCompilationResult comp = new DmnCompiler().compile(readSource(modelFile),
					resolverFor(modelFile, importPath), DmnCompilerOptions.optimized());
			if (!comp.isSuccess()) {
				String nextStep = "dmnc check " + modelFile + " --format json";
				if (json) {
					out.println(formatCompilerDiagnosticsJson("sanitize", modelFile, comp.diagnostics(), nextStep));
				} else {
					comp.diagnostics().forEach(d -> err.println(formatDiagnosticText(d)));
				}
				return EXIT_COMPILE_ERROR;
			}
			compiledModel = comp.compiledModel().orElseThrow();
		}
		String raw = Files.readString(payloadFile, StandardCharsets.UTF_8);
		DmnPayloadSanitizer.SanitizeResult res = DmnPayloadSanitizer.sanitizeJson(raw, caseId, compiledModel);
		String fixtureJson = res.toFixtureJson();
		if (outFile != null) {
			if (outFile.getParent() != null) {
				Files.createDirectories(outFile.getParent());
			}
			Files.writeString(outFile, fixtureJson + "\n", StandardCharsets.UTF_8);
		}
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"sanitize\",\"ok\":true,\"exitCode\":0,\"redactedPaths\":");
			appendJsonValue(sb, res.redactedPaths());
			sb.append(",\"floatPrecisionWarnings\":");
			appendJsonValue(sb, res.floatPrecisionWarnings());
			sb.append(",\"droppedUnknownInputs\":");
			appendJsonValue(sb, res.droppedUnknownInputs());
			sb.append(",\"fixture\":");
			sb.append(fixtureJson);
			sb.append('}');
			out.println(sb);
		} else {
			out.println("Sanitized payload -> fixture/v1 (redacted=" + res.redactedPaths().size() + ", floatWarnings="
					+ res.floatPrecisionWarnings().size() + ", dropped=" + res.droppedUnknownInputs().size() + ")");
			if (outFile != null) {
				out.println("Wrote: " + outFile);
			} else {
				out.println(fixtureJson);
			}
		}
		return EXIT_OK;
	}

	private int runInit(String[] args, boolean json) throws Exception {
		Path targetDir = null;
		String name = "DecisionPolicy";
		String target = "dmnir";
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--name") && i + 1 < args.length) {
				name = args[++i];
			} else if (a.startsWith("--name=")) {
				name = a.substring("--name=".length());
			} else if (a.equals("--target") && i + 1 < args.length) {
				target = args[++i];
			} else if (a.startsWith("--target=")) {
				target = a.substring("--target=".length());
			} else if (targetDir == null && !a.startsWith("-")) {
				targetDir = Path.of(a);
			} else {
				return usageError("init", json,
						"Usage: dmnc init <dir> [--name <project>] [--target dmnir|kafka|spark|flink|kql|duckdb|rust|wasm]");
			}
		}
		if (targetDir == null) {
			return usageError("init", json,
					"Usage: dmnc init <dir> [--name <project>] [--target dmnir|kafka|spark|flink|kql|duckdb|rust|wasm]");
		}
		DmnProjectScaffolder.InitResult res;
		try {
			res = DmnProjectScaffolder.init(targetDir, name, target);
		} catch (IllegalArgumentException ex) {
			return usageError("init", json, ex.getMessage());
		}
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"init\",\"ok\":true,\"exitCode\":0,\"target\":").append(jsonStr(res.target()))
					.append(",\"rootDir\":").append(jsonStr(res.rootDir().toString())).append(",\"createdFiles\":");
			appendJsonValue(sb, res.createdFiles());
			sb.append('}');
			out.println(sb);
		} else {
			out.println("Initialized DMN project (" + res.target() + ") in " + res.rootDir() + " ("
					+ res.createdFiles().size() + " file(s))");
		}
		return EXIT_OK;
	}

	private int runLoadGen(String[] args, boolean json, Path importPath) throws Exception {
		Path file = null;
		String target = "jsonl";
		String distribution = "boundary";
		long rows = 1000L;
		long seed = 42L;
		Path outFile = null;
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--target") && i + 1 < args.length) {
				target = args[++i];
			} else if (a.startsWith("--target=")) {
				target = a.substring("--target=".length());
			} else if (a.equals("--distribution") && i + 1 < args.length) {
				distribution = args[++i];
			} else if (a.startsWith("--distribution=")) {
				distribution = a.substring("--distribution=".length());
			} else if (a.equals("--rows") && i + 1 < args.length) {
				rows = Long.parseLong(args[++i]);
			} else if (a.startsWith("--rows=")) {
				rows = Long.parseLong(a.substring("--rows=".length()));
			} else if (a.equals("--seed") && i + 1 < args.length) {
				seed = Long.parseLong(args[++i]);
			} else if (a.startsWith("--seed=")) {
				seed = Long.parseLong(a.substring("--seed=".length()));
			} else if (a.equals("--out") && i + 1 < args.length) {
				outFile = Path.of(args[++i]);
			} else if (a.startsWith("--out=")) {
				outFile = Path.of(a.substring("--out=".length()));
			} else if (file == null && !a.startsWith("-")) {
				file = Path.of(a).toAbsolutePath().normalize();
			} else {
				return usageError("loadgen", json,
						"Usage: dmnc loadgen <file> --target kafka|spark|flink|kql|grpc|jsonl --out <file> [--rows N] [--seed S] [--distribution boundary|uniform|skewed]");
			}
		}
		if (file == null || outFile == null) {
			return usageError("loadgen", json,
					"Usage: dmnc loadgen <file> --target kafka|spark|flink|kql|grpc|jsonl --out <file> [--rows N] [--seed S] [--distribution boundary|uniform|skewed]");
		}
		DmnCompilationResult compiled = new DmnCompiler().compile(readSource(file), resolverFor(file, importPath),
				DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			String nextStep = "dmnc check " + file + " --format json";
			if (json) {
				out.println(formatCompilerDiagnosticsJson("loadgen", file, compiled.diagnostics(), nextStep));
			} else {
				compiled.diagnostics().forEach(d -> err.println(formatDiagnosticText(d)));
			}
			return EXIT_COMPILE_ERROR;
		}
		DmnLoadGenerator.LoadGenResult res;
		try {
			res = DmnLoadGenerator.generate(compiled.compiledModel().orElseThrow(), target, distribution, rows, seed,
					outFile);
		} catch (IllegalArgumentException ex) {
			return usageError("loadgen", json, ex.getMessage());
		}
		if (json) {
			out.println("{\"command\":\"loadgen\",\"ok\":true,\"exitCode\":0,\"target\":" + jsonStr(res.target())
					+ ",\"distribution\":" + jsonStr(res.distribution()) + ",\"rows\":" + res.rows() + ",\"bytes\":"
					+ res.bytes() + ",\"seed\":" + res.seed() + ",\"output\":" + jsonStr(res.outputPath().toString())
					+ ",\"elapsedMs\":" + res.elapsedMs() + ",\"rowsPerSec\":" + res.rowsPerSec()
					+ ",\"sampleCommand\":" + jsonStr(res.sampleCommand()) + "}");
		} else {
			out.println("Generated " + res.rows() + " " + res.target() + " load records (" + res.distribution()
					+ ", seed=" + res.seed() + ") -> " + res.outputPath() + " (" + res.bytes() + " bytes, "
					+ res.rowsPerSec() + " rows/s)");
			out.println("Run with: " + res.sampleCommand());
		}
		return EXIT_OK;
	}

	private int runDoctor(String[] args, boolean json) {
		Path dir = args.length >= 2 ? Path.of(args[1]) : Path.of(".");
		DmnProjectScaffolder.DoctorReport rep = DmnProjectScaffolder.doctor(dir);
		int code = rep.ok() ? EXIT_OK : EXIT_FAILURE;
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"doctor\",\"ok\":").append(rep.ok()).append(",\"exitCode\":").append(code)
					.append(",\"cliVersion\":").append(jsonStr(rep.cliVersion())).append(",\"javaVersion\":")
					.append(jsonStr(rep.javaVersion())).append(",\"checks\":[");
			for (int i = 0; i < rep.checks().size(); i++) {
				if (i > 0) {
					sb.append(',');
				}
				var c = rep.checks().get(i);
				sb.append("{\"name\":").append(jsonStr(c.name())).append(",\"ok\":").append(c.ok())
						.append(",\"detail\":").append(jsonStr(c.detail())).append('}');
			}
			sb.append("]}");
			out.println(sb);
		} else {
			out.println("dmnc doctor (" + (rep.ok() ? "OK" : "ISSUES FOUND") + "):");
			for (var c : rep.checks()) {
				out.println("  [" + (c.ok() ? "OK" : "FAIL") + "] " + c.name() + ": " + c.detail());
			}
		}
		return code;
	}

	private int runLint(String[] args, boolean json) throws Exception {
		if (args.length != 2) {
			return usageError("lint", json, "Usage: dmnc lint <file.decision> [--format text|json]");
		}
		Path file = Path.of(args[1]).toAbsolutePath().normalize();
		DmnModelLinter.LintReport rep = DmnModelLinter.lintDsl(Files.readString(file, StandardCharsets.UTF_8));
		int code = rep.cleanOfProvenFindings() ? EXIT_OK : EXIT_FAILURE;
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"lint\",\"ok\":").append(rep.cleanOfProvenFindings()).append(",\"exitCode\":")
					.append(code).append(",\"provenCount\":").append(rep.provenCount()).append(",\"heuristicCount\":")
					.append(rep.heuristicCount()).append(",\"findings\":[");
			for (int i = 0; i < rep.findings().size(); i++) {
				if (i > 0) {
					sb.append(',');
				}
				var f = rep.findings().get(i);
				sb.append("{\"code\":").append(jsonStr(f.code())).append(",\"category\":")
						.append(jsonStr(f.category().name())).append(",\"line\":").append(f.line1())
						.append(",\"decision\":").append(jsonStr(f.decisionName())).append(",\"message\":")
						.append(jsonStr(f.message())).append(",\"suggestion\":").append(jsonStr(f.suggestion()))
						.append('}');
			}
			sb.append("]}");
			out.println(sb);
		} else {
			out.println("Lint " + file.getFileName() + ": proven=" + rep.provenCount() + ", heuristic="
					+ rep.heuristicCount());
			for (var f : rep.findings()) {
				out.println("  [" + f.category() + ":" + f.code() + "] line " + f.line1() + " (" + f.decisionName()
						+ "): " + f.message());
			}
		}
		return code;
	}

	private int runBuild(String[] args, boolean json) throws Exception {
		Path profile = Path.of("dmn-build.json");
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--profile") && i + 1 < args.length) {
				profile = Path.of(args[++i]);
			} else if (a.startsWith("--profile=")) {
				profile = Path.of(a.substring("--profile=".length()));
			} else {
				return usageError("build", json, "Usage: dmnc build [--profile <dmn-build.json>] [--format text|json]");
			}
		}
		DmnBuildProfile.BuildResult res = DmnBuildProfile.execute(profile.toAbsolutePath().normalize());
		int code = res.ok() ? EXIT_OK : EXIT_COMPILE_ERROR;
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"build\",\"ok\":").append(res.ok()).append(",\"exitCode\":").append(code)
					.append(",\"target\":").append(jsonStr(res.target())).append(",\"outputPath\":")
					.append(jsonStr(res.outputPath().toString())).append(",\"copyableCli\":")
					.append(jsonStr(res.copyableCliCommand()));
			if (res.sha256() != null) {
				sb.append(",\"sha256\":").append(jsonStr(res.sha256())).append(",\"bytes\":").append(res.bytes());
			}
			if (res.error() != null) {
				sb.append(",\"error\":").append(jsonStr(res.error()));
			}
			sb.append('}');
			out.println(sb);
		} else if (res.ok()) {
			out.println("Built " + res.target() + " -> " + res.outputPath() + " (" + res.bytes() + " bytes, "
					+ res.sha256() + ")");
		} else {
			err.println("Build failed: " + res.error());
		}
		return code;
	}

	private int runWatch(String[] args, boolean json, Path importPath) throws Exception {
		Path file = null;
		boolean once = false;
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--once")) {
				once = true;
			} else if (file == null && !a.startsWith("-")) {
				file = Path.of(a).toAbsolutePath().normalize();
			} else {
				return usageError("watch", json, "Usage: dmnc watch <file.decision> [--once] [--format text|json]");
			}
		}
		if (file == null) {
			return usageError("watch", json, "Usage: dmnc watch <file.decision> [--once] [--format text|json]");
		}
		String lastDigest = null;
		while (true) {
			String content = Files.readString(file, StandardCharsets.UTF_8);
			String digest = DmnPrReviewCard.sha256Hex(content);
			if (!digest.equals(lastDigest)) {
				lastDigest = digest;
				int checkRc = runCheck(new String[]{"check", file.toString()}, json, importPath);
				int testRc = checkRc == EXIT_OK
						? runTest(new String[]{"test", file.toString()}, json, importPath)
						: checkRc;
				if (once) {
					return testRc;
				}
			}
			if (once) {
				return EXIT_OK;
			}
			Thread.sleep(500L);
		}
	}

	@SuppressWarnings("unchecked")
	private int runCounterfactual(String[] args, boolean json, Path importPath) throws Exception {
		Path file = null;
		String decision = null;
		String targetJson = null;
		String inputSpec = null;
		Set<String> immutable = new LinkedHashSet<>();
		int budget = DmnCounterfactualSearcher.DEFAULT_BUDGET;
		String solver = "heuristic";
		for (int i = 1; i < args.length; i++) {
			String a = args[i];
			if (a.equals("--decision") && i + 1 < args.length) {
				decision = args[++i];
			} else if (a.startsWith("--decision=")) {
				decision = a.substring("--decision=".length());
			} else if (a.equals("--target") && i + 1 < args.length) {
				targetJson = args[++i];
			} else if (a.startsWith("--target=")) {
				targetJson = a.substring("--target=".length());
			} else if (a.equals("--input") && i + 1 < args.length) {
				inputSpec = args[++i];
			} else if (a.startsWith("--input=")) {
				inputSpec = a.substring("--input=".length());
			} else if (a.equals("--immutable") && i + 1 < args.length) {
				for (String p : args[++i].split(",")) {
					if (!p.isBlank()) {
						immutable.add(p.trim());
					}
				}
			} else if (a.startsWith("--immutable=")) {
				for (String p : a.substring("--immutable=".length()).split(",")) {
					if (!p.isBlank()) {
						immutable.add(p.trim());
					}
				}
			} else if (a.equals("--budget") && i + 1 < args.length) {
				budget = Integer.parseInt(args[++i]);
			} else if (a.equals("--solver") && i + 1 < args.length) {
				solver = args[++i];
			} else if (a.startsWith("--solver=")) {
				solver = a.substring("--solver=".length());
			} else if (file == null && !a.startsWith("-")) {
				file = Path.of(a).toAbsolutePath().normalize();
			} else {
				return usageError("counterfactual", json,
						"Usage: dmnc counterfactual <file> --decision <name> --target <json-value> --input <json|@file> [--immutable <f1,f2>] [--budget <n>] [--solver heuristic|cp-sat]");
			}
		}
		if (file == null || decision == null || targetJson == null) {
			return usageError("counterfactual", json,
					"Usage: dmnc counterfactual <file> --decision <name> --target <json-value> --input <json|@file> [--immutable <f1,f2>] [--budget <n>] [--solver heuristic|cp-sat]");
		}
		String rawIn = "{}";
		if (inputSpec != null) {
			rawIn = inputSpec.startsWith("@")
					? Files.readString(Path.of(inputSpec.substring(1)), StandardCharsets.UTF_8)
					: inputSpec;
		}
		Object parsedIn = SimpleJsonParser.parse(rawIn);
		if (!(parsedIn instanceof Map<?, ?> m)) {
			return usageError("counterfactual", json, "--input must be a JSON object");
		}
		Map<String, Object> baseInputs = (Map<String, Object>) DmnValueCodec.decode(m, "$");
		Object desired = DmnValueCodec.decode(SimpleJsonParser.parse(targetJson), "$.target");

		DmnCounterfactualSearcher.CounterfactualResult res = DmnCounterfactualSearcher.search(readSource(file),
				resolverFor(file, importPath), baseInputs, decision, desired, immutable, budget, solver);
		boolean ok = res.status() == DmnCounterfactualSearcher.Status.COUNTERFACTUAL_FOUND
				|| res.status() == DmnCounterfactualSearcher.Status.ALREADY_SATISFIED;
		int code = ok ? EXIT_OK : EXIT_FAILURE;
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"counterfactual\",\"ok\":").append(ok).append(",\"exitCode\":").append(code)
					.append(",\"solver\":").append(jsonStr(solver)).append(",\"status\":")
					.append(jsonStr(res.status().name())).append(",\"solverStatus\":")
					.append(jsonStr(res.solverStatus().name())).append(",\"decision\":")
					.append(jsonStr(res.targetDecision())).append(",\"evaluatedCandidates\":")
					.append(res.evaluatedCandidates()).append(",\"explanation\":").append(jsonStr(res.explanation()))
					.append(",\"changedFields\":[");
			for (int i = 0; i < res.changedFields().size(); i++) {
				if (i > 0) {
					sb.append(',');
				}
				var fc = res.changedFields().get(i);
				sb.append("{\"field\":").append(jsonStr(fc.field())).append(",\"from\":");
				appendJsonValue(sb, fc.fromValue());
				sb.append(",\"to\":");
				appendJsonValue(sb, fc.toValue());
				sb.append('}');
			}
			sb.append("]}");
			out.println(sb);
		} else {
			out.println("[" + res.status() + "] " + res.explanation());
		}
		return code;
	}

	private int runImport(String[] args, boolean json) throws Exception {
		if (args.length < 2) {
			return usageError("import", json,
					"Usage: dmnc import <file.kql> --from kql [--model <Name>] [--out <file.decision>]");
		}
		Path file = Path.of(args[1]).toAbsolutePath().normalize();
		if (!Files.isRegularFile(file)) {
			return usageError("import", json, "File not found: " + file);
		}
		String from = "kql";
		String modelName = null;
		Path outPath = null;
		boolean verifyCpSat = false;
		for (int i = 2; i < args.length; i++) {
			String a = args[i];
			if ("--from".equals(a) && i + 1 < args.length) {
				from = args[++i];
			} else if (a.startsWith("--from=")) {
				from = a.substring("--from=".length());
			} else if ("--model".equals(a) && i + 1 < args.length) {
				modelName = args[++i];
			} else if (a.startsWith("--model=")) {
				modelName = a.substring("--model=".length());
			} else if ("--out".equals(a) && i + 1 < args.length) {
				outPath = Path.of(args[++i]).toAbsolutePath().normalize();
			} else if (a.startsWith("--out=")) {
				outPath = Path.of(a.substring("--out=".length())).toAbsolutePath().normalize();
			} else if ("--verify-cpsat".equals(a)) {
				verifyCpSat = true;
			} else {
				return usageError("import", json, "Unknown option: " + a);
			}
		}
		if (!"kql".equalsIgnoreCase(from)) {
			return usageError("import", json, "Unsupported --from source '" + from + "' (supported: kql)");
		}
		if (modelName == null || modelName.isBlank()) {
			String fn = file.getFileName().toString();
			int dot = fn.lastIndexOf('.');
			modelName = dot > 0 ? fn.substring(0, dot) : fn;
		}
		String kql = Files.readString(file, StandardCharsets.UTF_8);
		DmnKqlImporter.ImportResult res = DmnKqlImporter.importKql(kql, modelName);
		if (!res.ok()) {
			if (json) {
				out.println("{\"command\":\"import\",\"ok\":false,\"exitCode\":" + EXIT_COMPILE_ERROR
						+ ",\"from\":\"kql\",\"error\":"
						+ jsonStr(
								res.diagnostics().isEmpty() ? "Import failed" : res.diagnostics().getFirst().message())
						+ "}");
			} else {
				err.println("KQL import failed: "
						+ (res.diagnostics().isEmpty() ? "unknown error" : res.diagnostics().getFirst().message()));
			}
			return EXIT_COMPILE_ERROR;
		}
		if (outPath != null) {
			if (outPath.getParent() != null) {
				Files.createDirectories(outPath.getParent());
			}
			Files.writeString(outPath, res.dsl(), StandardCharsets.UTF_8);
		}
		Map<String, Object> cpsatAudit = null;
		if (verifyCpSat) {
			DmnSource liftedSrc = new DmnSource(
					DmnSourceId.of(outPath != null ? outPath.toUri().toString() : "urn:dmnc:import:kql.decision"),
					res.dsl().getBytes(StandardCharsets.UTF_8));
			DmnCompilationResult comp = new DmnCompiler().compile(liftedSrc);
			if (comp.isSuccess() && comp.compiledModel().isPresent()) {
				var verifier = ServiceLoader.load(io.finmsg.dmn.compiler.fixture.DmnTableHealthVerifierProvider.class)
						.findFirst();
				if (verifier.isPresent()) {
					cpsatAudit = verifier.get().proveTableHealth(comp.compiledModel().get(), null);
				} else {
					cpsatAudit = Map.of("ok", false, "available", false, "message",
							"Add io.finmsg.dmn:dmn-verifier-ortools to the classpath to run --verify-cpsat.");
				}
			} else {
				cpsatAudit = Map.of("ok", false, "error", "Lifted model failed to compile: " + comp.diagnostics());
			}
		}
		if (json) {
			StringBuilder sb = new StringBuilder();
			sb.append("{\"command\":\"import\",\"ok\":true,\"exitCode\":0,\"from\":\"kql\",\"modelName\":")
					.append(jsonStr(res.modelName())).append(",\"decisions\":");
			appendJsonValue(sb, res.decisions());
			sb.append(",\"inputs\":");
			appendJsonValue(sb, res.inputs());
			sb.append(",\"upstreamFeaturePrepKql\":").append(jsonStr(res.upstreamFeaturePrepKql()));
			sb.append(",\"diagnosticCount\":").append(res.diagnostics().size());
			if (outPath != null) {
				sb.append(",\"outputPath\":").append(jsonStr(outPath.toString()));
			}
			if (cpsatAudit != null) {
				sb.append(",\"cpsatAudit\":");
				appendJsonValue(sb, cpsatAudit);
			}
			sb.append(",\"dsl\":").append(jsonStr(res.dsl())).append('}');
			out.println(sb);
		} else {
			if (outPath != null) {
				out.println("Imported KQL -> " + outPath + " (" + res.decisions().size() + " decision(s), "
						+ res.diagnostics().size() + " diagnostic(s))");
			} else {
				out.print(res.dsl());
			}
			if (cpsatAudit != null) {
				out.println("CP-SAT audit: " + cpsatAudit);
			}
		}
		return EXIT_OK;
	}

	private static void appendJsonValue(StringBuilder sb, Object value) {
		DmnValueCodec.appendJson(sb, DmnValueCodec.toExactJsonObject(value));
	}

	private static DmnSource readSource(Path file) throws Exception {
		return new DmnSource(DmnSourceId.of(file.toUri().toString()), Files.readAllBytes(file));
	}

	private void printUsage() {
		out.println(
				"""
						Usage: dmnc <command> [options] [--format text|json]
						Commands:
						  check      <file> [--strict]                            Parse and compile model + imports
						  format     <file.decision> [--write|--check]            Format .decision canonically (or verify)
						  test       <file.decision>                              Run inline test blocks
						  synthesize <file.decision>                              Synthesize minimal witness test scenarios
						  inspect    <file.decision|file.dmn|file.dmnir>          Inspect model schema or DMNIR metadata/SHA-256
						  eval       <file> --input <json|@file> [--trace]        Evaluate model (with optional rule/dependency trace)
						  diff       <v1> <v2> --dataset <dataset.json>           Bounded policy replay diff between two model versions
						  compile    <file> --out <output> [--target dmnir|kql]   Compile to portable .dmnir or target artifact (e.g. KQL)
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
