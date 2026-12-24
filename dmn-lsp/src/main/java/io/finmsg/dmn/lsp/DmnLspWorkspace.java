package io.finmsg.dmn.lsp;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.cli.DmnDslTestRunner;
import io.finmsg.dmn.compiler.diff.DmnPolicyDiff;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarDmnExporter;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarProducer;
import io.finmsg.dmn.compiler.fixture.DmnBoundaryStepper;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher;
import io.finmsg.dmn.compiler.fixture.DmnInputSchema;
import io.finmsg.dmn.compiler.fixture.DmnPayloadSanitizer;
import io.finmsg.dmn.compiler.fixture.DmnTableHealthVerifierProvider;
import io.finmsg.dmn.compiler.fixture.DmnTargetPreflight;
import io.finmsg.dmn.compiler.fixture.DmnTargetedSynthesizer;
import io.finmsg.dmn.compiler.fixture.DmnTraceReplay;
import io.finmsg.dmn.compiler.fixture.DmnValueCodec;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import io.finmsg.dmn.frontend.dsl.*;
import io.finmsg.dmn.frontend.xml.dmn.DmnVersion;
import io.finmsg.dmn.frontend.xml.dmn.DmnXmlReader;
import io.finmsg.dmn.model.Definitions;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * Authoritative JVM workspace backing {@link DmnLspServer}: manages unsaved
 * document overlays, versioned stale-result discard, live compiler diagnostics,
 * comment-preserving formatting, bounded deterministic completions, and inline
 * test execution.
 */
public final class DmnLspWorkspace {

	private static final int MAX_COMPLETIONS = 64;

	private static final List<String> HIT_POLICIES = List.of("unique", "first", "priority", "any", "rule order",
			"output order", "collect", "collect sum", "collect min", "collect max", "collect count");

	private static final List<String> CORE_FEEL_BUILTINS = List.of("abs", "all", "any", "append", "ceiling",
			"concatenate", "contains", "count", "date", "date and time", "decimal", "distinct values", "duration",
			"ends with", "even", "flatten", "floor", "index of", "list contains", "lower case", "matches", "max",
			"mean", "min", "modulo", "not", "number", "odd", "product", "replace", "reverse", "round half even",
			"round half up", "sort", "split", "starts with", "string", "string length", "sublist", "substring", "sum",
			"time", "upper case");

	private static final List<String> BUILTIN_TYPES = List.of("number", "string", "boolean", "date", "time",
			"date and time", "duration", "years and months duration", "days and time duration", "Any");

	public record DocumentState(String uri, int version, String text) {
	}

	public record LspDiagnostic(SourceSpan.LspRange range, int severity, String code, String source, String message) {
	}

	public record CompletionItem(String label, int kind, String detail) {
	}

	public record TestCaseOutcome(String testName, boolean passed, List<String> failures, int line0) {
	}

	public record HoverResult(String markdown, SourceSpan.LspRange range) {
	}

	public record LspLocation(String uri, SourceSpan.LspRange range) {
	}

	public record DrgNode(String id, String name, String kind, String typeRef, String importAlias, String uri,
			SourceSpan.LspRange range) {
	}

	public record DrgEdge(String from, String to, String kind) {
	}

	public record DrgGraph(String uri, String modelName, String namespace, boolean stale, String mermaid,
			List<DrgNode> nodes, List<DrgEdge> edges) {
	}

	public record CompileResult(String outputPath, int bytes, String sha256) {
	}

	public record ExportResult(String dmnVersion, String outDir, String rootDocument, List<String> files) {
	}

	public record ConvertResult(String sourceKind, String outputPath, List<String> files) {
	}

	private final Map<String, DocumentState> documents = new ConcurrentHashMap<>();
	private final Map<String, DrgGraph> lastGoodDrgGraphs = new ConcurrentHashMap<>();
	private final Map<String, DslModel> lastGoodModels = new ConcurrentHashMap<>();
	private volatile Path workspaceRoot;
	private final DmnDslReader dslReader = new DmnDslReader();
	private final DmnCompiler compiler = new DmnCompiler();
	private final DmnDslTestRunner testRunner = new DmnDslTestRunner();

	public void setWorkspaceRoot(Path workspaceRoot) {
		this.workspaceRoot = workspaceRoot == null ? null : workspaceRoot.toAbsolutePath().normalize();
	}

	public List<DocumentState> openDocuments() {
		return List.copyOf(documents.values());
	}

	public DocumentState open(String uri, int version, String text) {
		DocumentState state = new DocumentState(Objects.requireNonNull(uri, "uri"), version,
				Objects.requireNonNull(text, "text"));
		documents.put(uri, state);
		return state;
	}

	public DocumentState change(String uri, int version, String text) {
		DocumentState state = new DocumentState(Objects.requireNonNull(uri, "uri"), version,
				Objects.requireNonNull(text, "text"));
		documents.put(uri, state);
		return state;
	}

	public void close(String uri) {
		if (uri != null) {
			documents.remove(uri);
			lastGoodDrgGraphs.remove(uri);
			lastGoodModels.remove(uri);
		}
	}

	public Optional<DocumentState> document(String uri) {
		return Optional.ofNullable(documents.get(uri));
	}

	/**
	 * Computes live diagnostics for {@code uri} at {@code expectedVersion}. Returns
	 * {@link Optional#empty()} if the document has moved to a newer version or the
	 * request was cancelled (stale-result discard).
	 */
	public Optional<List<LspDiagnostic>> computeDiagnostics(String uri, int expectedVersion,
			BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || doc.version() != expectedVersion || cancelled.getAsBoolean()) {
			return Optional.empty();
		}
		SourceLineIndex lineIndex = new SourceLineIndex(doc.text());
		List<LspDiagnostic> result = new ArrayList<>();
		try {
			DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
			DmnCompilationResult compiled = compiler.compile(src, resolverFor(uri), DmnCompilerOptions.optimized());
			if (isStale(uri, expectedVersion, cancelled)) {
				return Optional.empty();
			}
			for (DmnCompilerDiagnostic diag : compiled.diagnostics()) {
				// Report diagnostics belonging to this document (or cross-file import errors
				// originating from this document).
				boolean sameSource = diag.origin().sourceId().uri().toString().equals(uri);
				SourceSpan.LspRange range = sameSource && diag.origin().span().isPresent()
						? lineIndex.toLspRange(diag.origin().span().get())
						: new SourceSpan.LspRange(0, 0, 0, 1);
				String msg = sameSource ? diag.message() : "[" + diag.origin().sourceId() + "] " + diag.message();
				result.add(new LspDiagnostic(range, toLspSeverity(diag.severity()), diag.code(), "dmn-compiler", msg));
			}
		} catch (DmnModelLoadException e) {
			if (isStale(uri, expectedVersion, cancelled)) {
				return Optional.empty();
			}
			DmnDslParseException dpe = findDslParseException(e);
			if (dpe != null) {
				for (DmnDslDiagnostic diag : dpe.diagnostics()) {
					result.add(new LspDiagnostic(lineIndex.toLspRange(diag.span()), 1, diag.code(), "dmn-dsl",
							diag.message()));
				}
			} else {
				result.add(new LspDiagnostic(new SourceSpan.LspRange(0, 0, 0, 1), 1, "DMN_LOAD_ERROR", "dmn-compiler",
						e.getMessage() == null ? "Failed to load DMN model" : e.getMessage()));
			}
		} catch (Exception e) {
			if (isStale(uri, expectedVersion, cancelled)) {
				return Optional.empty();
			}
			result.add(new LspDiagnostic(new SourceSpan.LspRange(0, 0, 0, 1), 1, "DMN_INTERNAL_ERROR", "dmn-lsp",
					e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
		}
		if (isStale(uri, expectedVersion, cancelled)) {
			return Optional.empty();
		}
		return Optional.of(result);
	}

	/**
	 * Formats {@code uri} using the comment-preserving canonical
	 * {@link DmnDslFormatter}. Returns empty if the document has syntax errors.
	 */
	public Optional<Map<String, Object>> format(String uri, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean()) {
			return Optional.empty();
		}
		try {
			String formatted = dslReader.format(doc.text());
			if (cancelled.getAsBoolean()) {
				return Optional.empty();
			}
			SourceLineIndex index = new SourceLineIndex(doc.text());
			SourceSpan full = index.spanOf(0, doc.text().length());
			SourceSpan.LspRange range = index.toLspRange(full);
			Map<String, Object> edit = new LinkedHashMap<>();
			edit.put("range", toRangeMap(range));
			edit.put("newText", formatted);
			return Optional.of(edit);
		} catch (DmnDslParseException e) {
			return Optional.empty();
		}
	}

	/**
	 * Bounded, deterministic completion for declared types, record fields after
	 * {@code .}, inputs/decisions/BKMs in scope, hit policies, and core FEEL
	 * built-ins.
	 */
	public List<CompletionItem> complete(String uri, int line0, int utf16Char0, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean()) {
			return List.of();
		}
		String text = doc.text();
		String lineText = extractLine(text, line0);
		int safeCol = Math.max(0, Math.min(utf16Char0, lineText.length()));
		String beforeCursor = lineText.substring(0, safeCol);

		DslModel parsed = tryParseBestEffort(uri, text);

		// 1. Record field or imported-alias member completion after `<symbol>.`
		// (e.g., `Applicant.` or `DQ.Is`)
		int dotIdx = beforeCursor.lastIndexOf('.');
		if (dotIdx > 0) {
			String afterDot = beforeCursor.substring(dotIdx + 1);
			if (isIdentifierPrefix(afterDot)) {
				String ownerToken = extractTrailingIdentifier(beforeCursor.substring(0, dotIdx));
				if (!ownerToken.isEmpty() && parsed != null) {
					List<CompletionItem> importedMembers = completeImportedMembers(uri, parsed, ownerToken, afterDot);
					if (!importedMembers.isEmpty()) {
						return importedMembers;
					}
					List<CompletionItem> fields = completeRecordFields(parsed, ownerToken, afterDot);
					if (!fields.isEmpty()) {
						return fields;
					}
				}
			}
		}

		// 2. General scope completion (symbols, types, hit policies, core FEEL
		// built-ins)
		String prefix = extractTrailingIdentifier(beforeCursor).toLowerCase(Locale.ROOT);
		Map<String, CompletionItem> items = new LinkedHashMap<>();

		if (parsed != null) {
			// Inputs (LSP kind 6 = Variable)
			for (DslModel.DslInput in : parsed.inputs()) {
				addIfMatches(items, prefix, new CompletionItem(in.name(), 6, "input: " + in.typeRef()));
			}
			// Decisions (LSP kind 12 = Value)
			for (DslModel.DslDecision dec : parsed.decisions()) {
				addIfMatches(items, prefix, new CompletionItem(dec.name(), 12, "decision: " + dec.typeRef()));
			}
			// BKMs (LSP kind 3 = Function)
			for (DslModel.DslBkm bkm : parsed.bkms()) {
				String sig = bkm.parameters().stream().map(p -> p.name() + ": " + p.typeRef())
						.collect(java.util.stream.Collectors.joining(", "));
				addIfMatches(items, prefix, new CompletionItem(bkm.name(), 3, "bkm(" + sig + "): " + bkm.returnType()));
			}
			// Declared types (LSP kind 7 = Class/Struct)
			for (DslModel.DslType t : parsed.types()) {
				addIfMatches(items, prefix, new CompletionItem(t.name(), 7, "type " + t.kind().name().toLowerCase()));
			}
		}
		for (String t : BUILTIN_TYPES) {
			addIfMatches(items, prefix, new CompletionItem(t, 14, "FEEL type"));
		}
		for (String hp : HIT_POLICIES) {
			addIfMatches(items, prefix, new CompletionItem(hp, 14, "hit policy"));
		}
		for (String fn : CORE_FEEL_BUILTINS) {
			addIfMatches(items, prefix, new CompletionItem(fn, 3, "FEEL built-in"));
		}

		return items.values().stream().sorted(Comparator.comparing(CompletionItem::label)).limit(MAX_COMPLETIONS)
				.toList();
	}

	/**
	 * Executes inline {@code test "..."} blocks in {@code uri} using the
	 * authoritative {@link DmnDslTestRunner} with unsaved overlay resolution.
	 */
	public List<TestCaseOutcome> runTests(String uri) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return List.of();
		}
		DslModel ast = dslReader.parse(doc.text());
		Map<String, Integer> testLines = new LinkedHashMap<>();
		for (DslModel.DslTest t : ast.tests()) {
			testLines.put(t.name(), Math.max(0, t.span().startLine() - 1));
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnDslTestRunner.TestReport report = testRunner.run(src, resolverFor(uri));
		List<TestCaseOutcome> outcomes = new ArrayList<>();
		for (var r : report.results()) {
			outcomes.add(new TestCaseOutcome(r.testName(), r.passed(), r.failures(),
					testLines.getOrDefault(r.testName(), 0)));
		}
		return outcomes;
	}

	/**
	 * Computes Markdown hover information (declared/inferred FEEL and record types,
	 * BKM signatures, import summaries, and constraint summaries) at
	 * {@code (line0, utf16Char0)}.
	 */
	public Optional<HoverResult> hover(String uri, int line0, int utf16Char0, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean()) {
			return Optional.empty();
		}
		DslModel parsed = tryParseBestEffort(uri, doc.text());
		if (parsed == null || cancelled.getAsBoolean()) {
			return Optional.empty();
		}
		SourceLineIndex lineIndex = parsed.lineIndex().orElseGet(() -> new SourceLineIndex(doc.text()));
		DmnLspSymbolIndex.ResolvedModel root = new DmnLspSymbolIndex.ResolvedModel(uri, doc.text(), parsed, lineIndex);
		Map<String, DmnLspSymbolIndex.ResolvedModel> imports = resolveImports(uri, parsed);
		if (cancelled.getAsBoolean()) {
			return Optional.empty();
		}
		return DmnLspSymbolIndex.hover(root, imports, line0, utf16Char0);
	}

	/**
	 * Resolves go-to-definition for local declarations, record fields, import
	 * locations, and cross-file imported BKMs/decisions/types.
	 */
	public Optional<LspLocation> definition(String uri, int line0, int utf16Char0, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean()) {
			return Optional.empty();
		}
		DslModel parsed = tryParseBestEffort(uri, doc.text());
		if (parsed == null || cancelled.getAsBoolean()) {
			return Optional.empty();
		}
		SourceLineIndex lineIndex = parsed.lineIndex().orElseGet(() -> new SourceLineIndex(doc.text()));
		DmnLspSymbolIndex.ResolvedModel root = new DmnLspSymbolIndex.ResolvedModel(uri, doc.text(), parsed, lineIndex);
		Map<String, DmnLspSymbolIndex.ResolvedModel> imports = resolveImports(uri, parsed);
		if (cancelled.getAsBoolean()) {
			return Optional.empty();
		}
		return DmnLspSymbolIndex.definition(root, imports, line0, utf16Char0);
	}

	/**
	 * Computes the read-only DRG topology (JSON nodes/edges with source locations
	 * plus Mermaid diagram). On transient syntax errors, retains and returns the
	 * last-good graph for {@code uri} marked {@code stale = true}.
	 */
	public Optional<DrgGraph> drgGraph(String uri, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean()) {
			return Optional.empty();
		}
		try {
			DslModel parsed = dslReader.parse(doc.text());
			if (cancelled.getAsBoolean()) {
				return Optional.empty();
			}
			SourceLineIndex lineIndex = parsed.lineIndex().orElseGet(() -> new SourceLineIndex(doc.text()));
			DmnLspSymbolIndex.ResolvedModel root = new DmnLspSymbolIndex.ResolvedModel(uri, doc.text(), parsed,
					lineIndex);
			Map<String, DmnLspSymbolIndex.ResolvedModel> imports = resolveImports(uri, parsed);
			if (cancelled.getAsBoolean()) {
				return Optional.empty();
			}
			DrgGraph fresh = DmnLspSymbolIndex.buildDrgGraph(root, imports, false);
			lastGoodDrgGraphs.put(uri, fresh);
			return Optional.of(fresh);
		} catch (DmnDslParseException e) {
			DrgGraph cached = lastGoodDrgGraphs.get(uri);
			if (cached != null) {
				return Optional.of(new DrgGraph(cached.uri(), cached.modelName(), cached.namespace(), true,
						cached.mermaid(), cached.nodes(), cached.edges()));
			}
			return Optional.empty();
		}
	}

	/**
	 * Compiles {@code uri} (including unsaved cross-file overlays) to a portable
	 * DMNIR v1.0 artifact and writes it to {@code outPath} (or a sibling
	 * {@code <stem>.dmnir} file when {@code outPath} is null/blank).
	 */
	public CompileResult compileDmnIr(String uri, String outPath) throws IOException {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			throw new IllegalArgumentException("Document is not open: " + uri);
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrScalarProducer().produce(src, resolverFor(uri));
		byte[] bytes = verified.canonicalBytes();
		Path target = resolveOutputFile(uri, outPath, ".dmnir");
		if (target.getParent() != null) {
			Files.createDirectories(target.getParent());
		}
		Files.write(target, bytes);
		return new CompileResult(target.toString(), bytes.length, verified.sha256());
	}

	/**
	 * Compiles {@code uri} and exports standards-conforming DMN XML (default 1.6,
	 * also supports 1.5 and 1.3) to {@code outDir} (or a sibling
	 * {@code <stem>-dmn-xml/} directory when {@code outDir} is null/blank).
	 */
	public ExportResult exportDmnXml(String uri, String outDir, String dmnVersionStr) throws IOException {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			throw new IllegalArgumentException("Document is not open: " + uri);
		}
		DmnVersion version = parseDmnVersion(dmnVersionStr);
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrScalarProducer().produce(src, resolverFor(uri));
		var bundle = new DmnIrScalarDmnExporter().export(verified, version);
		Path targetDir = resolveOutputDir(uri, outDir, "-dmn-xml");
		Files.createDirectories(targetDir);
		List<String> files = new ArrayList<>();
		for (var entry : bundle.documents().entrySet()) {
			Files.writeString(targetDir.resolve(entry.getKey()), entry.getValue(), StandardCharsets.UTF_8);
			files.add(entry.getKey());
		}
		return new ExportResult(version.name(), targetDir.toString(), bundle.rootDocument(), List.copyOf(files));
	}

	/**
	 * Converts a DMN XML ({@code .dmn} / {@code .xml}) or portable DMNIR v1.0
	 * ({@code .dmnir}) file into canonical {@code .decision} DSL source. Writes the
	 * resulting file(s) to {@code outPath} (or sibling {@code <stem>.decision} when
	 * {@code outPath} is null/blank).
	 */
	public ConvertResult convertToDecision(String uri, String outPath) throws IOException {
		String lowerUri = uri == null ? "" : uri.toLowerCase(Locale.ROOT);
		DmnXmlReader xmlReader = new DmnXmlReader();
		if (lowerUri.endsWith(".dmnir")) {
			Path sourceFile = uriToLocalPath(uri);
			byte[] bytes = Files.readAllBytes(sourceFile);
			DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrArtifactReader().read(bytes);
			var bundle = new DmnIrScalarDmnExporter().export(verified, DmnVersion.DMN_1_6);
			if (bundle.documents().size() <= 1) {
				String xml = bundle.documents().get(bundle.rootDocument());
				Definitions defs = xmlReader.read(xml.getBytes(StandardCharsets.UTF_8));
				String dsl = DmnDslEmitter.emit(defs, DmnLspWorkspace::rewriteDmnExtToDecision);
				Path target = resolveOutputFile(uri, outPath, ".decision");
				if (target.getParent() != null) {
					Files.createDirectories(target.getParent());
				}
				Files.writeString(target, dsl, StandardCharsets.UTF_8);
				return new ConvertResult("dmnir", target.toString(), List.of(target.toString()));
			}
			Path targetDir = (outPath != null && !outPath.isBlank())
					? Path.of(outPath).toAbsolutePath().normalize()
					: sourceFile.getParent();
			Files.createDirectories(targetDir);
			List<String> written = new ArrayList<>();
			Path rootTarget = null;
			for (var entry : bundle.documents().entrySet()) {
				Definitions defs = xmlReader.read(entry.getValue().getBytes(StandardCharsets.UTF_8));
				String dsl = DmnDslEmitter.emit(defs, DmnLspWorkspace::rewriteDmnExtToDecision);
				String outFileName = rewriteDmnExtToDecision(entry.getKey());
				Path target = targetDir.resolve(outFileName);
				Files.writeString(target, dsl, StandardCharsets.UTF_8);
				written.add(target.toString());
				if (entry.getKey().equals(bundle.rootDocument())) {
					rootTarget = target;
				}
			}
			if (rootTarget == null && !written.isEmpty()) {
				rootTarget = Path.of(written.getFirst());
			}
			return new ConvertResult("dmnir", rootTarget == null ? "" : rootTarget.toString(), List.copyOf(written));
		}

		DocumentState openDoc = documents.get(uri);
		byte[] bytes = openDoc != null
				? openDoc.text().getBytes(StandardCharsets.UTF_8)
				: Files.readAllBytes(uriToLocalPath(uri));
		Definitions defs = xmlReader.read(bytes);
		String dsl = DmnDslEmitter.emit(defs);
		Path target = resolveOutputFile(uri, outPath, ".decision");
		if (target.getParent() != null) {
			Files.createDirectories(target.getParent());
		}
		Files.writeString(target, dsl, StandardCharsets.UTF_8);
		return new ConvertResult("dmn-xml", target.toString(), List.of(target.toString()));
	}

	private static String rewriteDmnExtToDecision(String pathOrName) {
		if (pathOrName == null) {
			return "";
		}
		String lower = pathOrName.toLowerCase(Locale.ROOT);
		if (lower.endsWith(".dmn")) {
			return pathOrName.substring(0, pathOrName.length() - ".dmn".length()) + ".decision";
		}
		if (lower.endsWith(".xml")) {
			return pathOrName.substring(0, pathOrName.length() - ".xml".length()) + ".decision";
		}
		return pathOrName;
	}

	private Map<String, DmnLspSymbolIndex.ResolvedModel> resolveImports(String importerUri, DslModel model) {
		if (model.imports().isEmpty()) {
			return Map.of();
		}
		Map<String, DmnLspSymbolIndex.ResolvedModel> out = new LinkedHashMap<>();
		DmnSourceId importerId = DmnSourceId.of(importerUri);
		DmnModelResolver resolver = resolverFor(importerUri);
		for (DslModel.DslImport imp : model.imports()) {
			try {
				DmnImportRequest req = new DmnImportRequest(importerId, imp.locationUri(), imp.namespace(),
						imp.alias());
				DmnResolutionResult res = resolver.resolve(req);
				Optional<DmnSource> resolvedSource = res.uniqueSource();
				if (resolvedSource.isPresent()) {
					DmnSource src = resolvedSource.get();
					String targetUri = src.id().uri().toString();
					String targetText = new String(src.content(), StandardCharsets.UTF_8);
					DslModel targetModel = tryParseBestEffort(targetUri, targetText);
					if (targetModel != null) {
						SourceLineIndex targetIdx = targetModel.lineIndex()
								.orElseGet(() -> new SourceLineIndex(targetText));
						out.put(imp.alias(),
								new DmnLspSymbolIndex.ResolvedModel(targetUri, targetText, targetModel, targetIdx));
					}
				}
			} catch (Exception ignored) {
				// Best-effort import resolution for editor navigation
			}
		}
		return out;
	}

	private List<CompletionItem> completeImportedMembers(String uri, DslModel model, String alias,
			String memberPrefix) {
		boolean isImportAlias = model.imports().stream().anyMatch(i -> i.alias().equals(alias));
		if (!isImportAlias) {
			return List.of();
		}
		Map<String, DmnLspSymbolIndex.ResolvedModel> imports = resolveImports(uri, model);
		DmnLspSymbolIndex.ResolvedModel target = imports.get(alias);
		if (target == null) {
			return List.of();
		}
		String lowerPrefix = memberPrefix.toLowerCase(Locale.ROOT);
		List<CompletionItem> out = new ArrayList<>();
		for (DslModel.DslBkm bkm : target.model().bkms()) {
			if (lowerPrefix.isEmpty() || bkm.name().toLowerCase(Locale.ROOT).startsWith(lowerPrefix)) {
				String sig = bkm.parameters().stream().map(p -> p.name() + ": " + p.typeRef())
						.collect(java.util.stream.Collectors.joining(", "));
				out.add(new CompletionItem(bkm.name(), 3, "bkm(" + sig + "): " + bkm.returnType()));
			}
		}
		for (DslModel.DslDecision dec : target.model().decisions()) {
			if (lowerPrefix.isEmpty() || dec.name().toLowerCase(Locale.ROOT).startsWith(lowerPrefix)) {
				out.add(new CompletionItem(dec.name(), 12, "decision: " + dec.typeRef()));
			}
		}
		for (DslModel.DslType t : target.model().types()) {
			if (lowerPrefix.isEmpty() || t.name().toLowerCase(Locale.ROOT).startsWith(lowerPrefix)) {
				out.add(new CompletionItem(t.name(), 7, "type " + t.kind().name().toLowerCase()));
			}
		}
		out.sort(Comparator.comparing(CompletionItem::label));
		return out.size() > MAX_COMPLETIONS ? out.subList(0, MAX_COMPLETIONS) : out;
	}

	private static Path resolveOutputFile(String uri, String explicitOutPath, String suffix) {
		if (explicitOutPath != null && !explicitOutPath.isBlank()) {
			return Path.of(explicitOutPath).toAbsolutePath().normalize();
		}
		Path sourceFile = uriToLocalPath(uri);
		String fileName = sourceFile.getFileName().toString();
		String stem = stripKnownModelExtension(fileName);
		return sourceFile.getParent().resolve(stem + suffix);
	}

	private static String stripKnownModelExtension(String fileName) {
		String lower = fileName.toLowerCase(Locale.ROOT);
		for (String ext : List.of(".decision", ".dmnir", ".dmn", ".xml")) {
			if (lower.endsWith(ext)) {
				return fileName.substring(0, fileName.length() - ext.length());
			}
		}
		return fileName;
	}

	private static Path resolveOutputDir(String uri, String explicitOutDir, String dirSuffix) {
		if (explicitOutDir != null && !explicitOutDir.isBlank()) {
			return Path.of(explicitOutDir).toAbsolutePath().normalize();
		}
		Path sourceFile = uriToLocalPath(uri);
		String fileName = sourceFile.getFileName().toString();
		String stem = fileName.endsWith(".decision")
				? fileName.substring(0, fileName.length() - ".decision".length())
				: fileName;
		return sourceFile.getParent().resolve(stem + dirSuffix);
	}

	private static Path uriToLocalPath(String uri) {
		URI parsed = URI.create(uri);
		if (!"file".equalsIgnoreCase(parsed.getScheme())) {
			throw new IllegalArgumentException("Explicit output path is required for non-file URI: " + uri);
		}
		return Path.of(parsed).toAbsolutePath().normalize();
	}

	private static DmnVersion parseDmnVersion(String versionStr) {
		if (versionStr == null || versionStr.isBlank() || "1.6".equals(versionStr) || "DMN_1_6".equals(versionStr)) {
			return DmnVersion.DMN_1_6;
		}
		return switch (versionStr) {
			case "1.5", "DMN_1_5" -> DmnVersion.DMN_1_5;
			case "1.3", "DMN_1_3" -> DmnVersion.DMN_1_3;
			default -> throw new IllegalArgumentException(
					"Unsupported DMN version: " + versionStr + " (supported: 1.6, 1.5, 1.3)");
		};
	}

	private List<CompletionItem> completeRecordFields(DslModel model, String ownerToken, String fieldPrefix) {
		String typeName = null;
		for (DslModel.DslInput in : model.inputs()) {
			if (in.name().equals(ownerToken)) {
				typeName = in.typeRef();
				break;
			}
		}
		if (typeName == null) {
			for (DslModel.DslDecision dec : model.decisions()) {
				if (dec.name().equals(ownerToken)) {
					typeName = dec.typeRef();
					break;
				}
			}
		}
		if (typeName == null) {
			return List.of();
		}
		String lowerPrefix = fieldPrefix.toLowerCase(Locale.ROOT);
		List<CompletionItem> out = new ArrayList<>();
		for (DslModel.DslType t : model.types()) {
			if (t.name().equals(typeName) && t.kind() == DslModel.TypeKind.RECORD) {
				for (DslModel.DslRecordField f : t.fields()) {
					if (lowerPrefix.isEmpty() || f.name().toLowerCase(Locale.ROOT).startsWith(lowerPrefix)) {
						out.add(new CompletionItem(f.name(), 5, f.typeRef())); // kind 5 = Field
					}
				}
			}
		}
		out.sort(Comparator.comparing(CompletionItem::label));
		return out.size() > MAX_COMPLETIONS ? out.subList(0, MAX_COMPLETIONS) : out;
	}

	/**
	 * Returns LSP {@code DocumentSymbol[]} outline for types (with record fields),
	 * inputs, BKMs, decisions, and inline tests.
	 */
	public List<Map<String, Object>> documentSymbols(String uri, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean()) {
			return List.of();
		}
		DslModel model = tryParseBestEffort(uri, doc.text());
		if (model == null || cancelled.getAsBoolean()) {
			return List.of();
		}
		SourceLineIndex index = new SourceLineIndex(doc.text());
		List<Map<String, Object>> symbols = new ArrayList<>();
		for (var t : model.types()) {
			List<Map<String, Object>> children = new ArrayList<>();
			for (var f : t.fields()) {
				children.add(symbolMap(f.name(), f.typeRef(), 8, index.toLspRange(f.span()), List.of()));
			}
			symbols.add(symbolMap(t.name(), t.kind().name().toLowerCase(Locale.ROOT), 23, index.toLspRange(t.span()),
					children));
		}
		for (var in : model.inputs()) {
			symbols.add(symbolMap(in.name(), in.typeRef(), 13, index.toLspRange(in.span()), List.of()));
		}
		for (var bkm : model.bkms()) {
			symbols.add(symbolMap(bkm.name(), bkm.returnType(), 12, index.toLspRange(bkm.span()), List.of()));
		}
		for (var dec : model.decisions()) {
			symbols.add(symbolMap(dec.name(), dec.typeRef(), 6, index.toLspRange(dec.span()), List.of()));
		}
		for (var test : model.tests()) {
			symbols.add(
					symbolMap("test \"" + test.name() + "\"", "test", 12, index.toLspRange(test.span()), List.of()));
		}
		return symbols;
	}

	private static Map<String, Object> symbolMap(String name, String detail, int kind, SourceSpan.LspRange range,
			List<Map<String, Object>> children) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("name", name);
		m.put("detail", detail);
		m.put("kind", kind);
		Map<String, Object> r = toRangeMap(range);
		m.put("range", r);
		m.put("selectionRange", r);
		if (!children.isEmpty()) {
			m.put("children", children);
		}
		return m;
	}

	/**
	 * Returns LSP {@code CodeLens[]} entries above each inline {@code test} block.
	 */
	public List<Map<String, Object>> codeLenses(String uri, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean()) {
			return List.of();
		}
		DslModel model = tryParseBestEffort(uri, doc.text());
		if (model == null || cancelled.getAsBoolean()) {
			return List.of();
		}
		SourceLineIndex index = new SourceLineIndex(doc.text());
		List<Map<String, Object>> lenses = new ArrayList<>();
		for (var dec : model.decisions()) {
			if (dec.table().isPresent()) {
				Map<String, Object> cmd = new LinkedHashMap<>();
				cmd.put("title", "✓ Prove Table Health");
				cmd.put("command", DmnLspServer.CMD_PROVE_TABLE_HEALTH);
				cmd.put("arguments", List.of(uri, dec.name()));
				Map<String, Object> lens = new LinkedHashMap<>();
				lens.put("range", toRangeMap(index.toLspRange(dec.span())));
				lens.put("command", cmd);
				lenses.add(lens);
			}
		}
		for (var test : model.tests()) {
			Map<String, Object> cmd = new LinkedHashMap<>();
			cmd.put("title", "▶ Run Test");
			cmd.put("command", DmnLspServer.CMD_RUN_TESTS);
			cmd.put("arguments", List.of(uri));
			Map<String, Object> lens = new LinkedHashMap<>();
			lens.put("range", toRangeMap(index.toLspRange(test.span())));
			lens.put("command", cmd);
			lenses.add(lens);
		}
		return lenses;
	}

	private DslModel tryParseBestEffort(String uri, String text) {
		try {
			DslModel parsed = dslReader.parse(text);
			lastGoodModels.put(uri, parsed);
			return parsed;
		} catch (DmnDslParseException e) {
			// Best-effort: strip trailing incomplete line (e.g. `Applicant.`) so symbols
			// declared earlier in the file remain available for completion; if mid-file,
			// fall back to last-good parsed AST for this URI.
			int lastNl = text.lastIndexOf('\n');
			if (lastNl > 0) {
				try {
					return dslReader.parse(text.substring(0, lastNl));
				} catch (DmnDslParseException ignored) {
					// Fall through to last-good cache
				}
			}
			return lastGoodModels.get(uri);
		}
	}

	@SuppressWarnings("unchecked")
	public Map<String, Object> evaluateDecision(String uri, String decisionName, Map<String, Object> rawInputs,
			BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult compiled = compiler.compile(src, resolverFor(uri), DmnCompilerOptions.optimized());
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		List<Map<String, Object>> requiredInputs = deriveRequiredInputs(uri, decisionName, cancelled);
		if (!compiled.isSuccess()) {
			String msg = compiled.diagnostics().isEmpty()
					? "Model failed to compile"
					: compiled.diagnostics().getFirst().message();
			Map<String, Object> err = new LinkedHashMap<>();
			err.put("ok", false);
			err.put("error", msg);
			err.put("requiredInputs", requiredInputs);
			return err;
		}
		DmnCompiledModel model = compiled.compiledModel().orElseThrow();
		List<String> decisions = new ArrayList<>(model.decisionSlots().keySet());
		Map<String, Object> feelInputs = rawInputs == null
				? Map.of()
				: (Map<String, Object>) DmnValueCodec.decode(rawInputs, "$");

		DmnNamedTracedResult traced;
		try {
			traced = model.evaluateWithTrace(feelInputs);
		} catch (RuntimeException ex) {
			Map<String, Object> err = new LinkedHashMap<>();
			err.put("ok", false);
			err.put("modelName", model.modelName());
			err.put("decisions", decisions);
			err.put("requiredInputs", requiredInputs);
			err.put("error", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
			return err;
		}

		Map<String, Object> results = new LinkedHashMap<>();
		if (decisionName != null && !decisionName.isBlank()) {
			if (!model.decisionSlots().containsKey(decisionName)) {
				return Map.of("ok", false, "error", "Unknown decision '" + decisionName + "'. Available: " + decisions,
						"decisions", decisions, "requiredInputs", requiredInputs);
			}
			results.put(decisionName, DmnValueCodec.toExactJsonObject(traced.outputs().get(decisionName)));
		} else {
			traced.outputs().forEach((k, v) -> results.put(k, DmnValueCodec.toExactJsonObject(v)));
		}

		List<Map<String, Object>> traceList = new ArrayList<>();
		for (DmnNamedDecisionTrace dt : traced.decisions()) {
			Map<String, Object> entry = new LinkedHashMap<>();
			entry.put("decision", dt.decisionName());
			entry.put("decisionId", dt.decisionId());
			entry.put("overridden", dt.overridden());
			entry.put("result", DmnValueCodec.toExactJsonObject(dt.result()));
			entry.put("evaluatedDependencies", dt.evaluatedDependencies());
			dt.hitPolicy().ifPresent(hp -> entry.put("hitPolicy", hp.name()));
			entry.put("matchedRuleIds", dt.matchedRuleIds());
			entry.put("selectedRuleIds", dt.selectedRuleIds());
			entry.put("usedDefaultOutput", dt.usedDefaultOutput());
			traceList.add(entry);
		}

		List<Map<String, Object>> nullOrigins = summarizeNullOrigins(traced, feelInputs, requiredInputs);

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("modelName", model.modelName());
		out.put("decisions", decisions);
		out.put("selectedDecision", decisionName == null ? "" : decisionName);
		out.put("requiredInputs", requiredInputs);
		out.put("results", results);
		out.put("trace", traceList);
		out.put("nullOrigins", nullOrigins);
		return out;
	}

	@SuppressWarnings("unchecked")
	public Map<String, Object> compareScenario(String uri, Map<String, Object> baselineInputs,
			Map<String, Object> candidateInputs, String baselineSourceText, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		DmnModelResolver resolver = resolverFor(uri);
		DmnSource candSrc = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult candComp = compiler.compile(candSrc, resolver, DmnCompilerOptions.optimized());
		if (!candComp.isSuccess()) {
			return Map.of("ok", false, "error",
					"Candidate model failed to compile: " + candComp.diagnostics().getFirst().message());
		}
		DmnCompiledModel candModel = candComp.compiledModel().orElseThrow();
		DmnCompiledModel baseModel = candModel;
		if (baselineSourceText != null && !baselineSourceText.isBlank()) {
			DmnSource baseSrc = new DmnSource(DmnSourceId.of(uri + "#baseline"),
					baselineSourceText.getBytes(StandardCharsets.UTF_8));
			DmnCompilationResult baseComp = compiler.compile(baseSrc, resolver, DmnCompilerOptions.optimized());
			if (!baseComp.isSuccess()) {
				return Map.of("ok", false, "error",
						"Baseline snapshot failed to compile: " + baseComp.diagnostics().getFirst().message());
			}
			baseModel = baseComp.compiledModel().orElseThrow();
		}
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		Map<String, Object> baseFeel = baselineInputs == null
				? Map.of()
				: (Map<String, Object>) DmnValueCodec.decode(baselineInputs, "$.baselineInputs");
		Map<String, Object> candFeel = candidateInputs == null
				? baseFeel
				: (Map<String, Object>) DmnValueCodec.decode(candidateInputs, "$.candidateInputs");

		DmnNamedTracedResult baseRes;
		DmnNamedTracedResult candRes;
		try {
			baseRes = baseModel.evaluateWithTrace(baseFeel);
			candRes = candModel.evaluateWithTrace(candFeel);
		} catch (RuntimeException ex) {
			return Map.of("ok", false, "error",
					ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
		}

		Set<String> allDecisions = new LinkedHashSet<>();
		allDecisions.addAll(baseModel.decisionSlots().keySet());
		allDecisions.addAll(candModel.decisionSlots().keySet());

		List<Map<String, Object>> deltas = new ArrayList<>();
		for (String dec : allDecisions) {
			Object bv = baseRes.outputs().get(dec);
			Object cv = candRes.outputs().get(dec);
			boolean outChanged = !DmnPolicyDiff.feelEquals(bv, cv);
			List<Integer> bSel = baseRes.decision(dec).map(DmnNamedDecisionTrace::selectedRuleIds).orElse(List.of());
			List<Integer> cSel = candRes.decision(dec).map(DmnNamedDecisionTrace::selectedRuleIds).orElse(List.of());
			boolean traceChanged = !bSel.equals(cSel);
			Map<String, Object> dm = new LinkedHashMap<>();
			dm.put("decision", dec);
			dm.put("baselineValue", DmnValueCodec.toExactJsonObject(bv));
			dm.put("candidateValue", DmnValueCodec.toExactJsonObject(cv));
			dm.put("outputChanged", outChanged);
			dm.put("traceChanged", traceChanged);
			dm.put("baselineSelectedRules", bSel);
			dm.put("candidateSelectedRules", cSel);
			deltas.add(dm);
		}

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("mode",
				(baselineSourceText != null && !baselineSourceText.isBlank())
						? "threshold_diff"
						: "duplicate_and_compare");
		out.put("deltas", deltas);
		return out;
	}

	private List<Map<String, Object>> deriveRequiredInputs(String uri, String decisionName, BooleanSupplier cancelled) {
		Optional<DrgGraph> graphOpt = drgGraph(uri, cancelled);
		if (graphOpt.isEmpty()) {
			return List.of();
		}
		DrgGraph graph = graphOpt.get();
		Map<String, DrgNode> byId = new LinkedHashMap<>();
		for (DrgNode n : graph.nodes()) {
			byId.put(n.id(), n);
		}
		Set<String> reachableInputIds = new LinkedHashSet<>();
		if (decisionName != null && !decisionName.isBlank()) {
			String startId = null;
			for (DrgNode n : graph.nodes()) {
				if ("decision".equals(n.kind()) && decisionName.equals(n.name())) {
					startId = n.id();
					break;
				}
			}
			if (startId != null) {
				Deque<String> queue = new ArrayDeque<>();
				Set<String> visited = new HashSet<>();
				queue.add(startId);
				visited.add(startId);
				while (!queue.isEmpty()) {
					String cur = queue.poll();
					DrgNode node = byId.get(cur);
					if (node != null && ("input".equals(node.kind()) || "imported_input".equals(node.kind()))) {
						reachableInputIds.add(node.id());
					}
					for (DrgEdge e : graph.edges()) {
						if (cur.equals(e.to()) && visited.add(e.from())) {
							queue.add(e.from());
						}
					}
				}
			}
		}
		List<Map<String, Object>> out = new ArrayList<>();
		for (DrgNode n : graph.nodes()) {
			boolean isInput = "input".equals(n.kind()) || "imported_input".equals(n.kind());
			if (isInput && (reachableInputIds.isEmpty() || reachableInputIds.contains(n.id()))) {
				Map<String, Object> m = new LinkedHashMap<>();
				m.put("name", n.name());
				m.put("typeRef", n.typeRef() == null ? "Any" : n.typeRef());
				out.add(m);
			}
		}
		return out;
	}

	private static List<Map<String, Object>> summarizeNullOrigins(DmnNamedTracedResult traced,
			Map<String, Object> inputs, List<Map<String, Object>> requiredInputs) {
		List<Map<String, Object>> origins = new ArrayList<>();
		Map<String, Object> outputsByName = traced.outputs();
		for (DmnNamedDecisionTrace dt : traced.decisions()) {
			if (dt.result() != null) {
				continue;
			}
			String reason;
			String detail;
			String missingInput = null;
			String explicitNullInput = null;
			for (Map<String, Object> req : requiredInputs) {
				String reqName = String.valueOf(req.get("name"));
				if (!inputs.containsKey(reqName)) {
					missingInput = reqName;
					break;
				}
				if (inputs.get(reqName) == null) {
					explicitNullInput = reqName;
				}
			}
			String nullDep = null;
			for (String dep : dt.evaluatedDependencies()) {
				if (outputsByName.containsKey(dep) && outputsByName.get(dep) == null) {
					nullDep = dep;
					break;
				}
			}
			if (dt.hitPolicy().isPresent() && dt.matchedRuleIds().isEmpty()) {
				reason = "NO_MATCH_WITHOUT_DEFAULT";
				detail = "Decision table '" + dt.decisionName()
						+ "' matched 0 rules and has no non-null default output.";
			} else if (nullDep != null) {
				reason = "PROPAGATED_NULL";
				detail = "Upstream dependency '" + nullDep + "' evaluated to null.";
			} else if (explicitNullInput != null) {
				reason = "EXPLICIT_NULL_INPUT";
				detail = "Input '" + explicitNullInput + "' was explicitly provided as null.";
			} else if (missingInput != null) {
				reason = "MISSING_INPUT";
				detail = "Required input '" + missingInput + "' was not supplied.";
			} else {
				reason = "FEEL_NULL_RESULT";
				detail = "FEEL expression for '" + dt.decisionName() + "' evaluated to null.";
			}
			List<Map<String, Object>> chain = new ArrayList<>();
			chain.add(Map.of("decision", dt.decisionName(), "reason", reason, "detail", detail));
			// Walk multi-hop upstream null dependencies
			Set<String> visitedDeps = new HashSet<>();
			visitedDeps.add(dt.decisionName());
			String hopDep = nullDep;
			while (hopDep != null && visitedDeps.add(hopDep)) {
				final String lookup = hopDep;
				Optional<DmnNamedDecisionTrace> up = traced.decision(lookup);
				if (up.isEmpty()) {
					break;
				}
				DmnNamedDecisionTrace udt = up.get();
				String upReason = (udt.hitPolicy().isPresent() && udt.matchedRuleIds().isEmpty())
						? "NO_MATCH_WITHOUT_DEFAULT"
						: "FEEL_NULL_RESULT";
				String upDetail = "Upstream decision '" + udt.decisionName() + "' evaluated to null.";
				String nextHop = null;
				for (String d2 : udt.evaluatedDependencies()) {
					if (outputsByName.containsKey(d2) && outputsByName.get(d2) == null) {
						nextHop = d2;
						upReason = "PROPAGATED_NULL";
						upDetail = "Propagated from '" + d2 + "'.";
						break;
					}
				}
				chain.add(Map.of("decision", udt.decisionName(), "reason", upReason, "detail", upDetail));
				hopDep = nextHop;
			}
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("decision", dt.decisionName());
			m.put("reason", reason);
			m.put("detail", detail);
			m.put("chain", chain);
			origins.add(m);
		}
		return origins;
	}

	public Map<String, Object> inputSchema(String uri, String decisionName, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult compiled = compiler.compile(src, resolverFor(uri), DmnCompilerOptions.optimized());
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		if (!compiled.isSuccess()) {
			return Map.of("ok", false, "error", compiled.diagnostics().getFirst().message());
		}
		Set<String> allowed = new LinkedHashSet<>();
		if (decisionName != null && !decisionName.isBlank()) {
			for (Map<String, Object> req : deriveRequiredInputs(uri, decisionName, cancelled)) {
				allowed.add(String.valueOf(req.get("name")));
			}
		}
		Map<String, Object> schema = DmnInputSchema.derive(compiled.compiledModel().orElseThrow(), allowed);
		Map<String, Object> out = new LinkedHashMap<>(schema);
		out.put("ok", true);
		return out;
	}

	@SuppressWarnings("unchecked")
	public Map<String, Object> stepBoundary(String uri, Map<String, Object> baseInputs, String fieldPath, String start,
			String end, String step, String decisionName, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult compiled = compiler.compile(src, resolverFor(uri), DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			return Map.of("ok", false, "error", compiled.diagnostics().getFirst().message());
		}
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		try {
			Map<String, Object> decodedBase = baseInputs == null
					? Map.of()
					: (Map<String, Object>) DmnValueCodec.decode(baseInputs, "$");
			DmnBoundaryStepper.StepReport rep = DmnBoundaryStepper.step(compiled.compiledModel().orElseThrow(),
					decodedBase, fieldPath, new java.math.BigDecimal(start), new java.math.BigDecimal(end),
					new java.math.BigDecimal(step), decisionName);
			List<Map<String, Object>> pts = new ArrayList<>(rep.points().size());
			for (var p : rep.points()) {
				Map<String, Object> pm = new LinkedHashMap<>();
				pm.put("value", p.value().toPlainString());
				pm.put("outputs", DmnValueCodec.toExactJsonObject(p.outputs()));
				pm.put("selectedRules", p.selectedRules());
				pm.put("outputFlipped", p.outputFlipped());
				pm.put("ruleFlipped", p.ruleFlipped());
				pts.add(pm);
			}
			List<String> flips = rep.flipValues().stream().map(java.math.BigDecimal::toPlainString).toList();
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("ok", true);
			out.put("fieldPath", rep.fieldPath());
			out.put("points", pts);
			out.put("flipValues", flips);
			return out;
		} catch (RuntimeException ex) {
			return Map.of("ok", false, "error",
					ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
		}
	}

	public Map<String, Object> targetPreflight(String uri, String target, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult compiled = compiler.compile(src, resolverFor(uri), DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			return Map.of("ok", false, "error", compiled.diagnostics().getFirst().message());
		}
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		try {
			DmnTargetPreflight.PreflightReport rep = DmnTargetPreflight.check(compiled.compiledModel().orElseThrow(),
					target);
			List<Map<String, Object>> warns = new ArrayList<>();
			for (var w : rep.warnings()) {
				warns.add(Map.of("code", w.code(), "target", w.target(), "decision", w.decisionName(), "message",
						w.message()));
			}
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("ok", true);
			out.put("target", rep.target());
			out.put("compatible", rep.compatible());
			out.put("warnings", warns);
			return out;
		} catch (RuntimeException ex) {
			return Map.of("ok", false, "error", ex.getMessage());
		}
	}

	@SuppressWarnings("unchecked")
	public Map<String, Object> ruleCoverage(String uri, List<Map<String, Object>> casesInputs,
			BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult compiled = compiler.compile(src, resolverFor(uri), DmnCompilerOptions.optimized());
		if (!compiled.isSuccess()) {
			return Map.of("ok", false, "error", compiled.diagnostics().getFirst().message());
		}
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		DmnCompiledModel model = compiled.compiledModel().orElseThrow();
		Map<String, Map<Integer, Integer>> selectedCounts = new LinkedHashMap<>();
		Map<String, Map<Integer, Integer>> matchedCounts = new LinkedHashMap<>();
		List<Map<String, Object>> inputsList = (casesInputs == null || casesInputs.isEmpty())
				? List.of(Map.of())
				: casesInputs;
		for (Map<String, Object> rawIn : inputsList) {
			Map<String, Object> feelIn = (Map<String, Object>) DmnValueCodec.decode(rawIn, "$");
			try {
				DmnNamedTracedResult traced = model.evaluateWithTrace(feelIn);
				for (DmnNamedDecisionTrace dt : traced.decisions()) {
					for (int r : dt.matchedRuleIds()) {
						matchedCounts.computeIfAbsent(dt.decisionName(), k -> new LinkedHashMap<>()).merge(r, 1,
								Integer::sum);
					}
					for (int r : dt.selectedRuleIds()) {
						selectedCounts.computeIfAbsent(dt.decisionName(), k -> new LinkedHashMap<>()).merge(r, 1,
								Integer::sum);
					}
				}
			} catch (RuntimeException ignored) {
				// Skip runtime-failing cases in coverage aggregation
			}
		}

		// Map decision table rule rows to 0-based line numbers in .decision text
		List<Map<String, Object>> markers = new ArrayList<>();
		String[] lines = doc.text().split("\\r?\\n", -1);
		String currentDecision = null;
		boolean inTable = false;
		int ruleIdx = -1;
		for (int line0 = 0; line0 < lines.length; line0++) {
			String trimmed = lines[line0].trim();
			if (trimmed.startsWith("decision ")) {
				String rest = trimmed.substring("decision ".length()).trim();
				int colon = rest.indexOf(':');
				currentDecision = (colon > 0 ? rest.substring(0, colon) : rest.split("\\s+")[0]).trim();
				inTable = false;
				ruleIdx = -1;
			} else if (currentDecision != null && trimmed.startsWith("table ")) {
				inTable = true;
				ruleIdx = -1;
			} else if (inTable && trimmed.startsWith("}")) {
				inTable = false;
			} else if (inTable && trimmed.startsWith("|")) {
				ruleIdx++;
				int sel = selectedCounts.getOrDefault(currentDecision, Map.of()).getOrDefault(ruleIdx, 0);
				int mat = matchedCounts.getOrDefault(currentDecision, Map.of()).getOrDefault(ruleIdx, 0);
				String status = sel > 0 ? "WINNING" : (mat > 0 ? "SHADOWED" : "UNMATCHED");
				Map<String, Object> mk = new LinkedHashMap<>();
				mk.put("line", line0);
				mk.put("decision", currentDecision);
				mk.put("ruleIndex", ruleIdx);
				mk.put("status", status);
				mk.put("selectedCount", sel);
				mk.put("matchedCount", mat);
				markers.add(mk);
			}
		}

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("caseCount", inputsList.size());
		out.put("markers", markers);
		return out;
	}

	public Map<String, Object> sanitizePayload(String uri, String rawPayloadJson, String caseId,
			BooleanSupplier cancelled) {
		DmnCompiledModel compiledModel = null;
		DocumentState doc = uri == null ? null : documents.get(uri);
		if (doc != null) {
			DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
			DmnCompilationResult compiled = compiler.compile(src, resolverFor(uri), DmnCompilerOptions.optimized());
			if (compiled.isSuccess()) {
				compiledModel = compiled.compiledModel().orElse(null);
			}
		}
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		try {
			DmnPayloadSanitizer.SanitizeResult res = DmnPayloadSanitizer.sanitizeJson(rawPayloadJson, caseId,
					compiledModel);
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("ok", true);
			out.put("fixture", res.fixtureV1());
			out.put("fixtureJson", res.toFixtureJson());
			out.put("redactedPaths", res.redactedPaths());
			out.put("floatPrecisionWarnings", res.floatPrecisionWarnings());
			out.put("droppedUnknownInputs", res.droppedUnknownInputs());
			return out;
		} catch (RuntimeException ex) {
			return Map.of("ok", false, "error", ex.getMessage());
		}
	}

	public Map<String, Object> synthesizeTarget(String uri, String targetDecision, Integer targetRuleIndex,
			Object targetOutputValue, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		Object decodedTarget = targetOutputValue == null ? null : DmnValueCodec.decode(targetOutputValue, "$");
		DmnTargetedSynthesizer.TargetResult res = DmnTargetedSynthesizer.synthesizeTarget(src, resolverFor(uri),
				targetDecision, targetRuleIndex, decodedTarget);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", res.status() == DmnTargetedSynthesizer.SynthesisStatus.RUNTIME_CONFIRMED);
		out.put("status", res.status().name());
		out.put("evaluatedCandidates", res.evaluatedCandidates());
		out.put("explanation", res.explanation());
		if (res.witness() != null) {
			out.put("witnessInputs", DmnValueCodec.toExactJsonObject(res.witness().inputs()));
			out.put("dslTestBlock", res.witness().dslTestBlock());
		}
		return out;
	}

	public Map<String, Object> explainOverlaps(String uri, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		List<DmnTargetedSynthesizer.OverlapExplanation> overlaps = DmnTargetedSynthesizer.explainOverlaps(src,
				resolverFor(uri));
		List<Map<String, Object>> list = new ArrayList<>();
		for (var o : overlaps) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("decision", o.decisionName());
			m.put("hitPolicy", o.hitPolicy());
			m.put("matchedRuleIds", o.matchedRuleIds());
			m.put("selectedRuleIds", o.selectedRuleIds());
			m.put("witnessInputs", DmnValueCodec.toExactJsonObject(o.witnessInputs()));
			m.put("explanation", o.explanation());
			list.add(m);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("overlaps", list);
		return out;
	}

	public Map<String, Object> proveTableHealth(String uri, String decisionName, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult comp = compiler.compile(src, resolverFor(uri), DmnCompilerOptions.optimized());
		if (!comp.isSuccess()) {
			return Map.of("ok", false, "error", "Model failed to compile: " + comp.diagnostics());
		}
		DmnCompiledModel compiled = comp.compiledModel().orElseThrow();
		for (DmnTableHealthVerifierProvider provider : java.util.ServiceLoader
				.load(DmnTableHealthVerifierProvider.class)) {
			return provider.proveTableHealth(compiled, decisionName);
		}
		return Map.of("ok", false, "available", false, "error",
				"No formal table-health verifier provider on classpath. Add io.finmsg.dmn:dmn-verifier-ortools to enable CP-SAT proofs.");
	}

	/**
	 * LSP {@code textDocument/signatureHelp} ({@code R16-21}): resolves local or
	 * imported BKM call signature at cursor position.
	 */
	public Map<String, Object> signatureHelp(String uri, int line0, int character0, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean()) {
			return null;
		}
		String lineText = extractLine(doc.text(), line0);
		int col = Math.min(Math.max(0, character0), lineText.length());
		String prefix = lineText.substring(0, col);
		int openParen = prefix.lastIndexOf('(');
		if (openParen < 1) {
			return null;
		}
		int activeParam = 0;
		for (int i = openParen + 1; i < prefix.length(); i++) {
			if (prefix.charAt(i) == ',') {
				activeParam++;
			}
		}
		String beforeParen = prefix.substring(0, openParen).trim();
		String callee = extractTrailingIdentifier(beforeParen);
		if (callee.isEmpty()) {
			return null;
		}

		// Search open documents for matching BKM signature
		for (DocumentState candidate : documents.values()) {
			DslModel parsed = lastGoodModels.get(candidate.uri());
			if (parsed == null) {
				try {
					parsed = dslReader.parse(candidate.text());
				} catch (Exception ignored) {
					continue;
				}
			}
			for (DslModel.DslBkm bkm : parsed.bkms()) {
				if (callee.equals(bkm.name())) {
					List<Map<String, Object>> params = new ArrayList<>();
					StringBuilder label = new StringBuilder(bkm.name()).append('(');
					for (int i = 0; i < bkm.parameters().size(); i++) {
						if (i > 0) {
							label.append(", ");
						}
						DslModel.DslParam p = bkm.parameters().get(i);
						String pLabel = p.name() + ": " + p.typeRef();
						label.append(pLabel);
						params.add(Map.of("label", pLabel));
					}
					label.append("): ").append(bkm.returnType());
					Map<String, Object> sig = new LinkedHashMap<>();
					sig.put("label", label.toString());
					sig.put("parameters", params);
					Map<String, Object> out = new LinkedHashMap<>();
					out.put("signatures", List.of(sig));
					out.put("activeSignature", 0);
					out.put("activeParameter", Math.min(activeParam, Math.max(0, params.size() - 1)));
					return out;
				}
			}
		}
		return null;
	}

	/**
	 * LSP {@code textDocument/references} ({@code R16-21}): finds all identifier
	 * occurrences across open documents (including unsaved overlays).
	 */
	public List<Map<String, Object>> references(String uri, int line0, int character0, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean()) {
			return List.of();
		}
		String symbol = identifierAt(extractLine(doc.text(), line0), character0);
		if (symbol.isEmpty()) {
			return List.of();
		}
		List<Map<String, Object>> locations = new ArrayList<>();
		for (DocumentState openDoc : documents.values()) {
			if (cancelled.getAsBoolean()) {
				return List.of();
			}
			for (SourceSpan.LspRange range : findWordOccurrences(openDoc.text(), symbol)) {
				Map<String, Object> loc = new LinkedHashMap<>();
				loc.put("uri", openDoc.uri());
				loc.put("range", toRangeMap(range));
				locations.add(loc);
			}
		}
		return locations;
	}

	/**
	 * LSP {@code textDocument/rename} ({@code R16-21}): builds a previewable
	 * cross-document {@code WorkspaceEdit} renaming the identifier at cursor.
	 */
	public Map<String, Object> rename(String uri, int line0, int character0, String newName,
			BooleanSupplier cancelled) {
		if (newName == null || newName.isBlank() || !isIdentifierPrefix(newName)) {
			return null;
		}
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean()) {
			return null;
		}
		String symbol = identifierAt(extractLine(doc.text(), line0), character0);
		if (symbol.isEmpty()) {
			return null;
		}
		Map<String, List<Map<String, Object>>> changes = new LinkedHashMap<>();
		for (DocumentState openDoc : documents.values()) {
			if (cancelled.getAsBoolean()) {
				return null;
			}
			List<SourceSpan.LspRange> ranges = findWordOccurrences(openDoc.text(), symbol);
			if (!ranges.isEmpty()) {
				List<Map<String, Object>> edits = new ArrayList<>(ranges.size());
				for (SourceSpan.LspRange r : ranges) {
					Map<String, Object> edit = new LinkedHashMap<>();
					edit.put("range", toRangeMap(r));
					edit.put("newText", newName);
					edits.add(edit);
				}
				changes.put(openDoc.uri(), edits);
			}
		}
		return changes.isEmpty() ? null : Map.of("changes", changes);
	}

	/**
	 * LSP {@code textDocument/codeAction} ({@code R16-21}): offers diagnostic quick
	 * fixes (e.g., declaring a missing {@code input} referenced in
	 * {@code requires}).
	 */
	public List<Map<String, Object>> codeActions(String uri, List<Map<String, Object>> diagnostics,
			BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null || cancelled.getAsBoolean() || diagnostics == null) {
			return List.of();
		}
		List<Map<String, Object>> actions = new ArrayList<>();
		String[] lines = doc.text().split("\\r?\\n", -1);
		int insertLine = 0;
		for (int i = 0; i < lines.length; i++) {
			String t = lines[i].trim();
			if (t.startsWith("model ") || t.startsWith("namespace ") || t.startsWith("id ") || t.startsWith("import ")
					|| t.startsWith("input ")) {
				insertLine = i + 1;
			}
		}
		Set<String> offered = new HashSet<>();
		for (Map<String, Object> diag : diagnostics) {
			String code = String.valueOf(diag.getOrDefault("code", ""));
			String msg = String.valueOf(diag.getOrDefault("message", ""));
			if ("DSL-UNKNOWN-REF".equals(code) || msg.contains("Unknown reference")) {
				int q1 = msg.indexOf('\'');
				int q2 = q1 >= 0 ? msg.indexOf('\'', q1 + 1) : -1;
				if (q1 >= 0 && q2 > q1 + 1) {
					String missingName = msg.substring(q1 + 1, q2);
					if (isIdentifierPrefix(missingName) && offered.add(missingName)) {
						SourceSpan.LspRange insRange = new SourceSpan.LspRange(insertLine, 0, insertLine, 0);
						Map<String, Object> textEdit = Map.of("range", toRangeMap(insRange), "newText",
								"input " + missingName + ": Any\n");
						Map<String, Object> action = new LinkedHashMap<>();
						action.put("title", "Declare missing input '" + missingName + "'");
						action.put("kind", "quickfix");
						action.put("edit", Map.of("changes", Map.of(uri, List.of(textEdit))));
						actions.add(action);
					}
				}
			}
		}
		return actions;
	}

	private static String identifierAt(String line, int col) {
		if (line == null || line.isEmpty()) {
			return "";
		}
		int idx = Math.min(Math.max(0, col), line.length());
		if (idx == line.length() && idx > 0) {
			idx--;
		}
		if (!isIdentChar(line.charAt(idx))) {
			if (idx > 0 && isIdentChar(line.charAt(idx - 1))) {
				idx--;
			} else {
				return "";
			}
		}
		int start = idx;
		while (start > 0 && isIdentChar(line.charAt(start - 1))) {
			start--;
		}
		int end = idx + 1;
		while (end < line.length() && isIdentChar(line.charAt(end))) {
			end++;
		}
		return line.substring(start, end);
	}

	private static boolean isIdentChar(char c) {
		return Character.isLetterOrDigit(c) || c == '_';
	}

	private static List<SourceSpan.LspRange> findWordOccurrences(String text, String word) {
		List<SourceSpan.LspRange> out = new ArrayList<>();
		String[] lines = text.split("\\r?\\n", -1);
		int len = word.length();
		for (int line0 = 0; line0 < lines.length; line0++) {
			String line = lines[line0];
			int from = 0;
			while ((from = line.indexOf(word, from)) >= 0) {
				boolean leftOk = from == 0 || !isIdentChar(line.charAt(from - 1));
				boolean rightOk = (from + len == line.length()) || !isIdentChar(line.charAt(from + len));
				if (leftOk && rightOk) {
					out.add(new SourceSpan.LspRange(line0, from, line0, from + len));
				}
				from += len;
			}
		}
		return out;
	}

	@SuppressWarnings("unchecked")
	public Map<String, Object> counterfactual(String uri, Map<String, Object> rawInputs, String targetDecision,
			Object rawDesiredOutput, List<String> immutableFields, int budget, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		Map<String, Object> decodedInputs = rawInputs == null
				? Map.of()
				: (Map<String, Object>) DmnValueCodec.decode(rawInputs, "$");
		Object desired = DmnValueCodec.decode(rawDesiredOutput, "$.targetOutput");
		Set<String> imm = immutableFields == null ? Set.of() : new LinkedHashSet<>(immutableFields);

		DmnCounterfactualSearcher.CounterfactualResult res = DmnCounterfactualSearcher.search(src, resolverFor(uri),
				decodedInputs, targetDecision, desired, imm, budget);
		List<Map<String, Object>> changes = new ArrayList<>();
		for (var fc : res.changedFields()) {
			Map<String, Object> cm = new LinkedHashMap<>();
			cm.put("field", fc.field());
			cm.put("from", DmnValueCodec.toExactJsonObject(fc.fromValue()));
			cm.put("to", DmnValueCodec.toExactJsonObject(fc.toValue()));
			changes.add(cm);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", res.status() == DmnCounterfactualSearcher.Status.COUNTERFACTUAL_FOUND
				|| res.status() == DmnCounterfactualSearcher.Status.ALREADY_SATISFIED);
		out.put("status", res.status().name());
		out.put("decision", res.targetDecision());
		out.put("baselineOutput", DmnValueCodec.toExactJsonObject(res.baselineOutput()));
		out.put("desiredOutput", DmnValueCodec.toExactJsonObject(res.desiredOutput()));
		out.put("changedFields", changes);
		if (res.counterfactualInputs() != null) {
			out.put("counterfactualInputs", DmnValueCodec.toExactJsonObject(res.counterfactualInputs()));
		}
		out.put("evaluatedCandidates", res.evaluatedCandidates());
		out.put("explanation", res.explanation());
		return out;
	}

	@SuppressWarnings("unchecked")
	public Map<String, Object> traceReplay(String uri, Map<String, Object> rawInputs, BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult compiled = compiler.compile(src, resolverFor(uri), DmnCompilerOptions.optimized());
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		if (!compiled.isSuccess()) {
			return Map.of("ok", false, "error", compiled.diagnostics().getFirst().message());
		}
		Map<String, Object> decodedInputs = rawInputs == null
				? Map.of()
				: (Map<String, Object>) DmnValueCodec.decode(rawInputs, "$");
		DmnTraceReplay.ReplaySession session = DmnTraceReplay.record(compiled.compiledModel().orElseThrow(),
				decodedInputs);
		List<Map<String, Object>> frames = new ArrayList<>(session.frames().size());
		for (var f : session.frames()) {
			Map<String, Object> fm = new LinkedHashMap<>();
			fm.put("stepIndex", f.stepIndex());
			fm.put("decision", f.decisionName());
			fm.put("decisionId", f.decisionId());
			fm.put("hitPolicy", f.hitPolicy());
			fm.put("evaluatedDependencies", f.evaluatedDependencies());
			fm.put("matchedRuleIds", f.matchedRuleIds());
			fm.put("selectedRuleIds", f.selectedRuleIds());
			fm.put("usedDefaultOutput", f.usedDefaultOutput());
			fm.put("result", DmnValueCodec.toExactJsonObject(f.result()));
			frames.add(fm);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", true);
		out.put("mode", session.mode());
		out.put("modelName", session.modelName());
		out.put("totalSteps", session.totalSteps());
		out.put("frames", frames);
		out.put("finalOutputs", DmnValueCodec.toExactJsonObject(session.finalOutputs()));
		return out;
	}

	public Map<String, Object> previewTarget(String uri, String target, String mode, String inputTable,
			BooleanSupplier cancelled) {
		DocumentState doc = documents.get(uri);
		if (doc == null) {
			return Map.of("ok", false, "error", "Document is not open in dmn-lsp: " + uri);
		}
		DmnSource src = new DmnSource(DmnSourceId.of(uri), doc.text().getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult compiled = compiler.compile(src, resolverFor(uri), DmnCompilerOptions.optimized());
		if (cancelled.getAsBoolean()) {
			return Map.of("ok", false, "error", "Cancelled");
		}
		if (!compiled.isSuccess()) {
			return Map.of("ok", false, "error", compiled.diagnostics().getFirst().message());
		}
		return DmnTargetPreviewHelper.preview(compiled.compiledModel().orElseThrow(), target, mode, inputTable);
	}

	private DmnModelResolver resolverFor(String uri) {
		Map<DmnSourceId, DmnSource> overlays = new LinkedHashMap<>();
		for (DocumentState state : documents.values()) {
			DmnSourceId id = DmnSourceId.of(state.uri());
			overlays.put(id, new DmnSource(id, state.text().getBytes(StandardCharsets.UTF_8)));
		}
		Path dir = workspaceRoot;
		try {
			URI parsed = URI.create(uri);
			if ("file".equalsIgnoreCase(parsed.getScheme())) {
				Path parent = Path.of(parsed).toAbsolutePath().normalize().getParent();
				if (dir == null || (parent != null && !parent.startsWith(dir))) {
					dir = parent;
				}
			}
		} catch (Exception ignored) {
			// Non-file URI (e.g. memory:/ or untitled:)
		}
		return new OverlayDmnModelResolver(overlays, dir);
	}

	private boolean isStale(String uri, int expectedVersion, BooleanSupplier cancelled) {
		DocumentState current = documents.get(uri);
		return current == null || current.version() != expectedVersion || cancelled.getAsBoolean();
	}

	private static void addIfMatches(Map<String, CompletionItem> items, String lowerPrefix, CompletionItem item) {
		if (lowerPrefix.isEmpty() || item.label().toLowerCase(Locale.ROOT).startsWith(lowerPrefix)) {
			items.putIfAbsent(item.label(), item);
		}
	}

	private static String extractLine(String text, int line0) {
		int cur = 0;
		int start = 0;
		int len = text.length();
		for (int i = 0; i < len; i++) {
			if (text.charAt(i) == '\n') {
				if (cur == line0) {
					int end = (i > start && text.charAt(i - 1) == '\r') ? i - 1 : i;
					return text.substring(start, end);
				}
				cur++;
				start = i + 1;
			}
		}
		return cur == line0 ? text.substring(start) : "";
	}

	private static boolean isIdentifierPrefix(String s) {
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (!(Character.isLetterOrDigit(c) || c == '_')) {
				return false;
			}
		}
		return true;
	}

	private static String extractTrailingIdentifier(String s) {
		int end = s.length();
		int start = end;
		while (start > 0) {
			char c = s.charAt(start - 1);
			if (Character.isLetterOrDigit(c) || c == '_') {
				start--;
			} else {
				break;
			}
		}
		return s.substring(start, end);
	}

	private static int toLspSeverity(DmnDiagnosticSeverity severity) {
		return switch (severity) {
			case ERROR -> 1;
			case WARNING -> 2;
			case INFO -> 3;
		};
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

	static Map<String, Object> toRangeMap(SourceSpan.LspRange range) {
		Map<String, Object> start = new LinkedHashMap<>();
		start.put("line", range.startLine());
		start.put("character", range.startCharacter());
		Map<String, Object> end = new LinkedHashMap<>();
		end.put("line", range.endLine());
		end.put("character", range.endCharacter());
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("start", start);
		out.put("end", end);
		return out;
	}
}
