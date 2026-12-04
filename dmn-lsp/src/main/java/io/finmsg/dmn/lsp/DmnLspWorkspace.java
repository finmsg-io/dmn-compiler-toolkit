package io.finmsg.dmn.lsp;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.cli.DmnDslTestRunner;
import io.finmsg.dmn.frontend.dsl.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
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

	private final Map<String, DocumentState> documents = new ConcurrentHashMap<>();
	private final DmnDslReader dslReader = new DmnDslReader();
	private final DmnCompiler compiler = new DmnCompiler();
	private final DmnDslTestRunner testRunner = new DmnDslTestRunner();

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

		DslModel parsed = tryParseBestEffort(text);

		// 1. Record field completion after `<symbol>.` (e.g., `Applicant.` or
		// `Applicant.Sc`)
		int dotIdx = beforeCursor.lastIndexOf('.');
		if (dotIdx > 0) {
			String afterDot = beforeCursor.substring(dotIdx + 1);
			if (isIdentifierPrefix(afterDot)) {
				String ownerToken = extractTrailingIdentifier(beforeCursor.substring(0, dotIdx));
				if (!ownerToken.isEmpty() && parsed != null) {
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

	private DslModel tryParseBestEffort(String text) {
		try {
			return dslReader.parse(text);
		} catch (DmnDslParseException e) {
			// Best-effort: strip trailing incomplete line (e.g. `Applicant.`) so symbols
			// declared earlier in the file remain available for completion.
			int lastNl = text.lastIndexOf('\n');
			if (lastNl > 0) {
				try {
					return dslReader.parse(text.substring(0, lastNl));
				} catch (DmnDslParseException ignored) {
					return null;
				}
			}
			return null;
		}
	}

	private DmnModelResolver resolverFor(String uri) {
		Map<DmnSourceId, DmnSource> overlays = new LinkedHashMap<>();
		for (DocumentState state : documents.values()) {
			DmnSourceId id = DmnSourceId.of(state.uri());
			overlays.put(id, new DmnSource(id, state.text().getBytes(StandardCharsets.UTF_8)));
		}
		Path dir = null;
		try {
			URI parsed = URI.create(uri);
			if ("file".equalsIgnoreCase(parsed.getScheme())) {
				dir = Path.of(parsed).toAbsolutePath().normalize().getParent();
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
