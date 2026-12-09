package io.finmsg.dmn.frontend.dsl;

import io.finmsg.dmn.frontend.dsl.DslModel.*;
import io.finmsg.dmn.frontend.dsl.grammar.DecisionDslBaseVisitor;
import io.finmsg.dmn.frontend.dsl.grammar.DecisionDslLexer;
import io.finmsg.dmn.frontend.dsl.grammar.DecisionDslParser;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.antlr.v4.runtime.*;

/**
 * ANTLR4-backed bounded parser for the {@code .decision} authoring DSL with
 * full {@link SourceSpan} and {@link FeelSourceMap} provenance.
 */
final class DmnDslParser {

	private DmnDslParser() {
	}

	static DslModel parse(String source, DmnDslReadOptions options) {
		Objects.requireNonNull(source, "source");
		Objects.requireNonNull(options, "options");
		if (source.startsWith("\uFEFF")) {
			source = source.substring(1);
		}
		byte[] utf8 = source.getBytes(StandardCharsets.UTF_8);
		if (utf8.length > options.maxBytes()) {
			throw new DmnDslParseException(new DmnDslDiagnostic("DSL-LIMIT-BYTES", SourceSpan.point(1, 1, 0),
					"DSL source exceeds maxBytes=" + options.maxBytes() + " (actual=" + utf8.length + ")"));
		}

		SourceLineIndex lineIndex = new SourceLineIndex(source);
		List<DmnDslDiagnostic> diagnostics = new ArrayList<>();
		CharStream charStream = CharStreams.fromString(source);
		DecisionDslLexer lexer = new DecisionDslLexer(charStream);
		lexer.removeErrorListeners();
		lexer.addErrorListener(new DiagnosticErrorListener("DSL-LEXER", lineIndex, diagnostics));

		CommonTokenStream tokens = new CommonTokenStream(lexer);
		DecisionDslParser parser = new DecisionDslParser(tokens);
		parser.removeErrorListeners();
		parser.addErrorListener(new DiagnosticErrorListener("DSL-SYNTAX", lineIndex, diagnostics));

		DecisionDslParser.DecisionFileContext tree = parser.decisionFile();
		if (!diagnostics.isEmpty()) {
			throw new DmnDslParseException(diagnostics);
		}

		tokens.fill();
		List<DslComment> comments = new ArrayList<>();
		for (Token tok : tokens.getTokens()) {
			int type = tok.getType();
			if (type == DecisionDslLexer.LINE_COMMENT || type == DecisionDslLexer.BLOCK_COMMENT) {
				SourceSpan cSpan = lineIndex.spanOfInclusive(tok.getStartIndex(), tok.getStopIndex());
				comments.add(new DslComment(tok.getText(), type == DecisionDslLexer.BLOCK_COMMENT, cSpan));
			}
		}

		AstBuilder builder = new AstBuilder(source, charStream, tokens, lineIndex, comments, options, diagnostics);
		DslModel model = builder.build(tree);
		if (!diagnostics.isEmpty()) {
			throw new DmnDslParseException(diagnostics);
		}
		return model;
	}

	private static final class DiagnosticErrorListener extends BaseErrorListener {
		private final String code;
		private final SourceLineIndex lineIndex;
		private final List<DmnDslDiagnostic> diagnostics;

		private DiagnosticErrorListener(String code, SourceLineIndex lineIndex, List<DmnDslDiagnostic> diagnostics) {
			this.code = code;
			this.lineIndex = lineIndex;
			this.diagnostics = diagnostics;
		}

		@Override
		public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line, int charPositionInLine,
				String msg, RecognitionException e) {
			SourceSpan span;
			if (offendingSymbol instanceof Token token && token.getStartIndex() >= 0
					&& token.getStopIndex() >= token.getStartIndex()) {
				span = lineIndex.spanOfInclusive(token.getStartIndex(), token.getStopIndex());
			} else {
				int safeLine = Math.max(1, line);
				int safeCol = Math.max(1, charPositionInLine + 1);
				int offset = lineIndex.offsetOf(safeLine, safeCol);
				span = lineIndex.spanOf(offset, offset);
			}
			diagnostics.add(new DmnDslDiagnostic(code, span, msg));
		}
	}

	private static final class AstBuilder extends DecisionDslBaseVisitor<Void> {
		private final String source;
		private final CharStream input;
		private final CommonTokenStream tokens;
		private final SourceLineIndex lineIndex;
		private final List<DslComment> comments;
		private final DmnDslReadOptions options;
		private final List<DmnDslDiagnostic> diagnostics;

		private String modelName;
		private SourceSpan modelDeclSpan = SourceSpan.point(1, 1, 0);
		private String namespace;
		private SourceSpan namespaceDeclSpan = SourceSpan.point(1, 1, 0);
		private Optional<String> modelId = Optional.empty();
		private Optional<SourceSpan> idDeclSpan = Optional.empty();
		private final List<DslImport> imports = new ArrayList<>();
		private final List<DslType> types = new ArrayList<>();
		private final List<DslInput> inputs = new ArrayList<>();
		private final List<DslBkm> bkms = new ArrayList<>();
		private final List<DslDecision> decisions = new ArrayList<>();
		private final List<DslTest> tests = new ArrayList<>();
		private int declarations = 0;

		private AstBuilder(String source, CharStream input, CommonTokenStream tokens, SourceLineIndex lineIndex,
				List<DslComment> comments, DmnDslReadOptions options, List<DmnDslDiagnostic> diagnostics) {
			this.source = source;
			this.input = input;
			this.tokens = tokens;
			this.lineIndex = lineIndex;
			this.comments = comments;
			this.options = options;
			this.diagnostics = diagnostics;
		}

		DslModel build(DecisionDslParser.DecisionFileContext ctx) {
			for (DecisionDslParser.StatementContext stmt : ctx.statement()) {
				visit(stmt);
			}
			if (modelName == null || modelName.isBlank()) {
				error("DSL-MISSING-MODEL", SourceSpan.point(1, 1, 0), "Missing required 'model <name>' declaration.");
			}
			if (namespace == null || namespace.isBlank()) {
				error("DSL-MISSING-NAMESPACE", SourceSpan.point(1, 1, 0),
						"Missing required 'namespace \"<uri>\"' declaration.");
			}
			if (!diagnostics.isEmpty()) {
				return null;
			}
			SourceSpan docSpan = lineIndex.spanOf(0, source.length());
			return new DslModel(modelName, namespace, modelId, imports, types, inputs, bkms, decisions, tests, docSpan,
					Optional.of(lineIndex), comments, modelDeclSpan, namespaceDeclSpan, idDeclSpan);
		}

		@Override
		public Void visitModelDecl(DecisionDslParser.ModelDeclContext ctx) {
			if (modelName != null) {
				error("DSL-DUPLICATE-HEADER", span(ctx), "Duplicate 'model' declaration.");
			}
			modelName = unquote(ctx.nameExpr());
			modelDeclSpan = span(ctx);
			return null;
		}

		@Override
		public Void visitNamespaceDecl(DecisionDslParser.NamespaceDeclContext ctx) {
			if (namespace != null) {
				error("DSL-DUPLICATE-HEADER", span(ctx), "Duplicate 'namespace' declaration.");
			}
			namespace = unquoteString(ctx.STRING().getText());
			namespaceDeclSpan = span(ctx);
			return null;
		}

		@Override
		public Void visitIdDecl(DecisionDslParser.IdDeclContext ctx) {
			if (modelId.isPresent()) {
				error("DSL-DUPLICATE-HEADER", span(ctx), "Duplicate 'id' declaration.");
			}
			modelId = Optional.of(unquoteString(ctx.STRING().getText()));
			idDeclSpan = Optional.of(span(ctx));
			return null;
		}

		@Override
		public Void visitImportDecl(DecisionDslParser.ImportDeclContext ctx) {
			SourceSpan s = span(ctx);
			checkDeclLimit(s);
			String alias = unquote(ctx.nameExpr());
			String location = unquoteString(ctx.STRING(0).getText());
			String ns = unquoteString(ctx.STRING(1).getText());
			imports.add(new DslImport(alias, location, ns, s));
			return null;
		}

		@Override
		public Void visitTypeDecl(DecisionDslParser.TypeDeclContext ctx) {
			SourceSpan s = span(ctx);
			checkDeclLimit(s);
			String name = unquote(ctx.nameExpr());
			Optional<String> id = ctx.STRING() == null
					? Optional.empty()
					: Optional.of(unquoteString(ctx.STRING().getText()));
			if (ctx.recordTypeBody() != null) {
				List<DslRecordField> fields = new ArrayList<>();
				for (var fieldCtx : ctx.recordTypeBody().recordField()) {
					String fieldName = unquote(fieldCtx.nameExpr());
					String fieldType = exactText(fieldCtx.typeRef());
					Optional<FeelSourceMap> constraintMap = fieldCtx.constraintExpr() == null
							? Optional.empty()
							: Optional.of(singleFeelMap(fieldCtx.constraintExpr()));
					Optional<String> constraint = constraintMap.map(FeelSourceMap::normalizedFeel);
					fields.add(new DslRecordField(fieldName, fieldType, constraint, constraintMap, span(fieldCtx)));
				}
				if (fields.isEmpty()) {
					error("DSL-EMPTY-RECORD", s, "Record type '" + name + "' must declare at least one field.");
					return null;
				}
				types.add(new DslType(name, id, TypeKind.RECORD, Optional.empty(), Optional.empty(), Optional.empty(),
						fields, s));
			} else if (ctx.collectionTypeBody() != null) {
				String elemType = exactText(ctx.collectionTypeBody().typeRef());
				types.add(new DslType(name, id, TypeKind.COLLECTION, Optional.of(elemType), Optional.empty(),
						Optional.empty(), List.of(), s));
			} else if (ctx.aliasTypeBody() != null) {
				String baseType = exactText(ctx.aliasTypeBody().typeRef());
				Optional<FeelSourceMap> constraintMap = ctx.aliasTypeBody().constraintExpr() == null
						? Optional.empty()
						: Optional.of(singleFeelMap(ctx.aliasTypeBody().constraintExpr()));
				Optional<String> constraint = constraintMap.map(FeelSourceMap::normalizedFeel);
				types.add(new DslType(name, id, TypeKind.ALIAS, Optional.of(baseType), constraint, constraintMap,
						List.of(), s));
			}
			return null;
		}

		@Override
		public Void visitInputDecl(DecisionDslParser.InputDeclContext ctx) {
			SourceSpan s = span(ctx);
			checkDeclLimit(s);
			String name = unquote(ctx.nameExpr());
			Optional<String> id = ctx.STRING() == null
					? Optional.empty()
					: Optional.of(unquoteString(ctx.STRING().getText()));
			String typeRef = exactText(ctx.typeRef());
			inputs.add(new DslInput(name, id, typeRef, s));
			return null;
		}

		@Override
		public Void visitBkmDecl(DecisionDslParser.BkmDeclContext ctx) {
			SourceSpan s = span(ctx);
			checkDeclLimit(s);
			String name = unquote(ctx.nameExpr());
			Optional<String> id = ctx.STRING() == null
					? Optional.empty()
					: Optional.of(unquoteString(ctx.STRING().getText()));
			List<DslParam> params = new ArrayList<>();
			if (ctx.paramList() != null) {
				for (var p : ctx.paramList().param()) {
					params.add(new DslParam(unquote(p.nameExpr()), exactText(p.typeRef()), span(p)));
				}
			}
			String returnType = exactText(ctx.typeRef());
			List<DslRef> uses = ctx.usesClause() == null ? List.of() : extractRefs(ctx.usesClause().refList());
			FeelSourceMap bodyMap = multilineFeelMap(ctx.feelBody());
			bkms.add(new DslBkm(name, id, params, returnType, uses, bodyMap.normalizedFeel(), Optional.of(bodyMap), s));
			return null;
		}

		@Override
		public Void visitDecisionDecl(DecisionDslParser.DecisionDeclContext ctx) {
			SourceSpan s = span(ctx);
			checkDeclLimit(s);
			String name = unquote(ctx.nameExpr());
			Optional<String> id = ctx.STRING() == null
					? Optional.empty()
					: Optional.of(unquoteString(ctx.STRING().getText()));
			String typeRef = exactText(ctx.typeRef());
			List<DslRef> requires = new ArrayList<>();
			List<DslRef> uses = new ArrayList<>();
			for (var clause : ctx.decisionClause()) {
				if (clause.requiresClause() != null) {
					requires.addAll(extractRefs(clause.requiresClause().refList()));
				} else if (clause.usesClause() != null) {
					uses.addAll(extractRefs(clause.usesClause().refList()));
				}
			}
			if (ctx.tableBlock() != null) {
				DslTable table = buildTable(ctx.tableBlock());
				if (table != null) {
					decisions.add(new DslDecision(name, id, typeRef, requires, uses, Optional.empty(), Optional.empty(),
							Optional.of(table), s));
				}
			} else {
				FeelSourceMap bodyMap = multilineFeelMap(ctx.feelBody());
				decisions.add(new DslDecision(name, id, typeRef, requires, uses, Optional.of(bodyMap.normalizedFeel()),
						Optional.of(bodyMap), Optional.empty(), s));
			}
			return null;
		}

		@Override
		public Void visitTestDecl(DecisionDslParser.TestDeclContext ctx) {
			SourceSpan s = span(ctx);
			checkDeclLimit(s);
			String name = unquoteString(ctx.STRING().getText());
			List<DslTestEntry> givens = new ArrayList<>();
			List<DslTestEntry> expects = new ArrayList<>();
			for (var entryCtx : ctx.testEntry()) {
				String entryName = unquote(entryCtx.nameExpr());
				FeelSourceMap exprMap = multilineTokenFeelMap(entryCtx.testExpr());
				DslTestEntry entry = new DslTestEntry(entryName, exprMap.normalizedFeel(), Optional.of(exprMap),
						span(entryCtx));
				if (entryCtx.kind.getType() == DecisionDslParser.GIVEN) {
					givens.add(entry);
				} else {
					expects.add(entry);
				}
			}
			if (expects.isEmpty()) {
				error("DSL-TEST-EMPTY", s, "Test '" + name + "' must declare at least one 'expect' assertion.");
				return null;
			}
			tests.add(new DslTest(name, givens, expects, s));
			return null;
		}

		private DslTable buildTable(DecisionDslParser.TableBlockContext ctx) {
			String hitPolicy = exactText(ctx.hitPolicy());
			var header = ctx.tableHeader();
			List<DslTableInput> inCols = new ArrayList<>();
			for (var inCtx : header.tableInputCol()) {
				FeelSourceMap exprMap = singleFeelMap(inCtx.expr);
				Optional<String> type = inCtx.typeRef() == null
						? Optional.empty()
						: Optional.of(exactText(inCtx.typeRef()));
				inCols.add(new DslTableInput(exprMap.normalizedFeel(), type, Optional.empty(), Optional.of(exprMap),
						span(inCtx)));
			}
			List<DslTableOutput> outCols = new ArrayList<>();
			for (var outCtx : header.tableOutputCol()) {
				Optional<String> outName = outCtx.name == null ? Optional.empty() : Optional.of(unquote(outCtx.name));
				if (outName.isPresent() && outName.get().equals("_")) {
					outName = Optional.empty();
				}
				Optional<String> outType = Optional.of(exactText(outCtx.type));
				Optional<FeelSourceMap> defMap = outCtx.defExpr == null
						? Optional.empty()
						: Optional.of(singleFeelMap(outCtx.defExpr));
				Optional<String> defExpr = defMap.map(FeelSourceMap::normalizedFeel);
				outCols.add(new DslTableOutput(outName, outType, defExpr, defMap, span(outCtx)));
			}

			List<DslTableRule> rules = new ArrayList<>();
			for (var ruleCtx : ctx.tableRule()) {
				int arrowTokenIndex = ruleCtx.ARROW().getSymbol().getTokenIndex();
				List<String> inEntries = new ArrayList<>();
				List<String> outEntries = new ArrayList<>();
				List<FeelSourceMap> inMaps = new ArrayList<>();
				List<FeelSourceMap> outMaps = new ArrayList<>();
				for (var cell : ruleCtx.ruleCell()) {
					FeelSourceMap cellMap = singleFeelMap(cell);
					if (cell.getStart().getTokenIndex() < arrowTokenIndex) {
						inEntries.add(cellMap.normalizedFeel());
						inMaps.add(cellMap);
					} else {
						outEntries.add(cellMap.normalizedFeel());
						outMaps.add(cellMap);
					}
				}
				if (inEntries.size() != inCols.size() || outEntries.size() != outCols.size()) {
					error("DSL-TABLE-ARITY", span(ruleCtx),
							"Rule arity mismatch: expected " + inCols.size() + " inputs and " + outCols.size()
									+ " outputs, got " + inEntries.size() + " and " + outEntries.size());
					continue;
				}
				rules.add(new DslTableRule(inEntries, outEntries, inMaps, outMaps, span(ruleCtx)));
			}
			return new DslTable(hitPolicy, inCols, outCols, rules, span(ctx));
		}

		private List<DslRef> extractRefs(DecisionDslParser.RefListContext ctx) {
			List<DslRef> refs = new ArrayList<>();
			for (var refCtx : ctx.elementRef()) {
				Optional<String> alias = refCtx.alias == null ? Optional.empty() : Optional.of(refCtx.alias.getText());
				String target = unquote(refCtx.target);
				Optional<String> explicitId = refCtx.explicitId == null
						? Optional.empty()
						: Optional.of(refCtx.explicitId.getText());
				refs.add(new DslRef(alias, target, explicitId, span(refCtx)));
			}
			return refs;
		}

		private void checkDeclLimit(SourceSpan span) {
			if (++declarations > options.maxDeclarations()) {
				throw new DmnDslParseException(new DmnDslDiagnostic("DSL-LIMIT-DECLS", span,
						"DSL model exceeds maxDeclarations=" + options.maxDeclarations()));
			}
		}

		private FeelSourceMap multilineFeelMap(DecisionDslParser.FeelBodyContext ctx) {
			FeelSourceMap.Builder builder = new FeelSourceMap.Builder();
			int firstOrigStart = -1;
			int lastOrigEnd = -1;
			for (var lineCtx : ctx.feelLine()) {
				TrimmedSlice slice = trimmedSlice(lineCtx);
				if (!slice.text().isEmpty()) {
					if (firstOrigStart < 0) {
						firstOrigStart = slice.startOffset();
					}
					lastOrigEnd = slice.endOffset();
					builder.appendSegment(slice.text(), slice.startOffset(), slice.endOffset());
				}
			}
			SourceSpan hostSpan = firstOrigStart >= 0 ? lineIndex.spanOf(firstOrigStart, lastOrigEnd) : span(ctx);
			return builder.build(hostSpan);
		}

		private FeelSourceMap multilineTokenFeelMap(ParserRuleContext ctx) {
			if (ctx == null || ctx.getStart() == null || ctx.getStop() == null) {
				return singleFeelMap(ctx);
			}
			int startTokIdx = ctx.getStart().getTokenIndex();
			int stopTokIdx = ctx.getStop().getTokenIndex();
			if (startTokIdx < 0 || stopTokIdx < startTokIdx) {
				return singleFeelMap(ctx);
			}
			FeelSourceMap.Builder builder = new FeelSourceMap.Builder();
			int firstOrigStart = -1;
			int lastOrigEnd = -1;
			int runStartCp = -1;
			int runStopCp = -1;
			List<Token> range = tokens.getTokens(startTokIdx, stopTokIdx);
			if (range != null) {
				for (Token tok : range) {
					if (tok.getChannel() != Token.DEFAULT_CHANNEL) {
						continue;
					}
					if (tok.getType() == DecisionDslLexer.NEWLINE) {
						if (runStartCp >= 0) {
							TrimmedSlice slice = trimmedSlice(runStartCp, runStopCp);
							if (!slice.text().isEmpty()) {
								if (firstOrigStart < 0) {
									firstOrigStart = slice.startOffset();
								}
								lastOrigEnd = slice.endOffset();
								builder.appendSegment(slice.text(), slice.startOffset(), slice.endOffset());
							}
							runStartCp = -1;
							runStopCp = -1;
						}
					} else {
						if (runStartCp < 0) {
							runStartCp = tok.getStartIndex();
						}
						runStopCp = tok.getStopIndex();
					}
				}
			}
			if (runStartCp >= 0) {
				TrimmedSlice slice = trimmedSlice(runStartCp, runStopCp);
				if (!slice.text().isEmpty()) {
					if (firstOrigStart < 0) {
						firstOrigStart = slice.startOffset();
					}
					lastOrigEnd = slice.endOffset();
					builder.appendSegment(slice.text(), slice.startOffset(), slice.endOffset());
				}
			}
			SourceSpan hostSpan = firstOrigStart >= 0 ? lineIndex.spanOf(firstOrigStart, lastOrigEnd) : span(ctx);
			return builder.build(hostSpan);
		}

		private FeelSourceMap singleFeelMap(ParserRuleContext ctx) {
			TrimmedSlice slice = trimmedSlice(ctx);
			SourceSpan hostSpan = lineIndex.spanOf(slice.startOffset(), slice.endOffset());
			return FeelSourceMap.singleSpan(slice.text(), hostSpan);
		}

		private record TrimmedSlice(String text, int startOffset, int endOffset) {
		}

		private TrimmedSlice trimmedSlice(ParserRuleContext ctx) {
			if (ctx == null || ctx.getStart() == null || ctx.getStop() == null) {
				return new TrimmedSlice("", 0, 0);
			}
			return trimmedSlice(ctx.getStart().getStartIndex(), ctx.getStop().getStopIndex());
		}

		private TrimmedSlice trimmedSlice(int cpStart, int cpStop) {
			if (cpStart < 0 || cpStop < cpStart) {
				int safe = lineIndex.codePointToUtf16Offset(Math.max(0, cpStart));
				return new TrimmedSlice("", safe, safe);
			}
			int utf16Start = lineIndex.codePointToUtf16Offset(cpStart);
			int utf16End = lineIndex.codePointToUtf16Offset(cpStop + 1);
			String raw = source.substring(utf16Start, utf16End);
			int lead = 0;
			int len = raw.length();
			while (lead < len && raw.charAt(lead) <= ' ') {
				lead++;
			}
			int trail = len;
			while (trail > lead && raw.charAt(trail - 1) <= ' ') {
				trail--;
			}
			int origStart = utf16Start + lead;
			int origEnd = utf16Start + trail;
			return new TrimmedSlice(raw.substring(lead, trail), origStart, origEnd);
		}

		private String exactText(ParserRuleContext ctx) {
			return trimmedSlice(ctx).text();
		}

		private SourceSpan span(ParserRuleContext ctx) {
			if (ctx == null || ctx.getStart() == null) {
				return SourceSpan.point(1, 1, 0);
			}
			int start = Math.max(0, ctx.getStart().getStartIndex());
			int stop = ctx.getStop() == null ? start : Math.max(start, ctx.getStop().getStopIndex());
			return lineIndex.spanOfInclusive(start, stop);
		}

		private static String unquote(DecisionDslParser.NameExprContext ctx) {
			if (ctx.STRING() != null) {
				return unquoteString(ctx.STRING().getText());
			}
			return ctx.getText();
		}

		private static String unquoteString(String literal) {
			StringBuilder out = new StringBuilder();
			for (int i = 1; i < literal.length() - 1; i++) {
				char c = literal.charAt(i);
				if (c == '\\' && i + 1 < literal.length() - 1) {
					char next = literal.charAt(++i);
					switch (next) {
						case '"' -> out.append('"');
						case '\\' -> out.append('\\');
						case 'n' -> out.append('\n');
						case 'r' -> out.append('\r');
						case 't' -> out.append('\t');
						default -> out.append(next);
					}
				} else {
					out.append(c);
				}
			}
			return out.toString();
		}

		private void error(String code, SourceSpan span, String message) {
			diagnostics.add(new DmnDslDiagnostic(code, span, message));
		}
	}
}
