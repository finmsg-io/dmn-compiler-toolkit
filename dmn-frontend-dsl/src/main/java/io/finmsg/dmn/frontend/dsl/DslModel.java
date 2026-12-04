package io.finmsg.dmn.frontend.dsl;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable AST representation of a {@code .decision} DSL document with full
 * {@link SourceSpan} provenance across all declarations and embedded FEEL
 * expressions.
 */
public record DslModel(String name, String namespace, Optional<String> id, List<DslImport> imports, List<DslType> types,
		List<DslInput> inputs, List<DslBkm> bkms, List<DslDecision> decisions, List<DslTest> tests, SourceSpan span,
		Optional<SourceLineIndex> lineIndex, List<DslComment> comments, SourceSpan modelDeclSpan,
		SourceSpan namespaceDeclSpan, Optional<SourceSpan> idDeclSpan) {

	public DslModel {
		imports = List.copyOf(imports);
		types = List.copyOf(types);
		inputs = List.copyOf(inputs);
		bkms = List.copyOf(bkms);
		decisions = List.copyOf(decisions);
		tests = List.copyOf(tests);
		span = Objects.requireNonNull(span, "span");
		lineIndex = Objects.requireNonNull(lineIndex, "lineIndex");
		comments = List.copyOf(comments);
		modelDeclSpan = Objects.requireNonNull(modelDeclSpan, "modelDeclSpan");
		namespaceDeclSpan = Objects.requireNonNull(namespaceDeclSpan, "namespaceDeclSpan");
		idDeclSpan = Objects.requireNonNull(idDeclSpan, "idDeclSpan");
	}

	public DslModel(String name, String namespace, Optional<String> id, List<DslImport> imports, List<DslType> types,
			List<DslInput> inputs, List<DslBkm> bkms, List<DslDecision> decisions, List<DslTest> tests, SourceSpan span,
			Optional<SourceLineIndex> lineIndex) {
		this(name, namespace, id, imports, types, inputs, bkms, decisions, tests, span, lineIndex, List.of(),
				SourceSpan.point(1, 1), SourceSpan.point(1, 1), Optional.empty());
	}

	public DslModel(String name, String namespace, Optional<String> id, List<DslImport> imports, List<DslType> types,
			List<DslInput> inputs, List<DslBkm> bkms, List<DslDecision> decisions, List<DslTest> tests) {
		this(name, namespace, id, imports, types, inputs, bkms, decisions, tests, SourceSpan.point(1, 1),
				Optional.empty(), List.of(), SourceSpan.point(1, 1), SourceSpan.point(1, 1), Optional.empty());
	}

	public record DslComment(String text, boolean block, SourceSpan span) {
		public DslComment {
			Objects.requireNonNull(text, "text");
			Objects.requireNonNull(span, "span");
		}
	}

	public record DslImport(String alias, String locationUri, String namespace, SourceSpan span) {
		public DslImport {
			Objects.requireNonNull(span, "span");
		}

		public DslImport(String alias, String locationUri, String namespace, int line) {
			this(alias, locationUri, namespace, SourceSpan.point(line, 1));
		}

		public int line() {
			return span.startLine();
		}
	}

	public enum TypeKind {
		RECORD, COLLECTION, ALIAS
	}

	public record DslType(String name, Optional<String> id, TypeKind kind, Optional<String> elementOrBaseType,
			Optional<String> constraint, Optional<FeelSourceMap> constraintSourceMap, List<DslRecordField> fields,
			SourceSpan span) {
		public DslType {
			fields = List.copyOf(fields);
			Objects.requireNonNull(constraintSourceMap, "constraintSourceMap");
			Objects.requireNonNull(span, "span");
		}

		public DslType(String name, Optional<String> id, TypeKind kind, Optional<String> elementOrBaseType,
				Optional<String> constraint, List<DslRecordField> fields, int line) {
			this(name, id, kind, elementOrBaseType, constraint, Optional.empty(), fields, SourceSpan.point(line, 1));
		}

		public int line() {
			return span.startLine();
		}
	}

	public record DslRecordField(String name, String typeRef, Optional<String> constraint,
			Optional<FeelSourceMap> constraintSourceMap, SourceSpan span) {
		public DslRecordField {
			Objects.requireNonNull(constraintSourceMap, "constraintSourceMap");
			Objects.requireNonNull(span, "span");
		}

		public DslRecordField(String name, String typeRef, Optional<String> constraint, int line) {
			this(name, typeRef, constraint, Optional.empty(), SourceSpan.point(line, 1));
		}

		public int line() {
			return span.startLine();
		}
	}

	public record DslInput(String name, Optional<String> id, String typeRef, SourceSpan span) {
		public DslInput {
			Objects.requireNonNull(span, "span");
		}

		public DslInput(String name, Optional<String> id, String typeRef, int line) {
			this(name, id, typeRef, SourceSpan.point(line, 1));
		}

		public int line() {
			return span.startLine();
		}
	}

	public record DslParam(String name, String typeRef, SourceSpan span) {
		public DslParam {
			Objects.requireNonNull(span, "span");
		}

		public DslParam(String name, String typeRef) {
			this(name, typeRef, SourceSpan.point(1, 1));
		}
	}

	public record DslBkm(String name, Optional<String> id, List<DslParam> parameters, String returnType,
			List<DslRef> uses, String bodyFeel, Optional<FeelSourceMap> bodySourceMap, SourceSpan span) {
		public DslBkm {
			parameters = List.copyOf(parameters);
			uses = List.copyOf(uses);
			Objects.requireNonNull(bodySourceMap, "bodySourceMap");
			Objects.requireNonNull(span, "span");
		}

		public DslBkm(String name, Optional<String> id, List<DslParam> parameters, String returnType, List<DslRef> uses,
				String bodyFeel, int line) {
			this(name, id, parameters, returnType, uses, bodyFeel, Optional.empty(), SourceSpan.point(line, 1));
		}

		public int line() {
			return span.startLine();
		}
	}

	public record DslRef(Optional<String> importAlias, String name, Optional<String> explicitElementId,
			SourceSpan span) {
		public DslRef {
			Objects.requireNonNull(span, "span");
		}

		public DslRef(Optional<String> importAlias, String name, Optional<String> explicitElementId) {
			this(importAlias, name, explicitElementId, SourceSpan.point(1, 1));
		}
	}

	public record DslDecision(String name, Optional<String> id, String typeRef, List<DslRef> requires,
			List<DslRef> uses, Optional<String> literalFeel, Optional<FeelSourceMap> literalSourceMap,
			Optional<DslTable> table, SourceSpan span) {
		public DslDecision {
			requires = List.copyOf(requires);
			uses = List.copyOf(uses);
			Objects.requireNonNull(literalSourceMap, "literalSourceMap");
			Objects.requireNonNull(span, "span");
		}

		public DslDecision(String name, Optional<String> id, String typeRef, List<DslRef> requires, List<DslRef> uses,
				Optional<String> literalFeel, Optional<DslTable> table, int line) {
			this(name, id, typeRef, requires, uses, literalFeel, Optional.empty(), table, SourceSpan.point(line, 1));
		}

		public int line() {
			return span.startLine();
		}
	}

	public record DslTable(String hitPolicy, List<DslTableInput> inputs, List<DslTableOutput> outputs,
			List<DslTableRule> rules, SourceSpan span) {
		public DslTable {
			inputs = List.copyOf(inputs);
			outputs = List.copyOf(outputs);
			rules = List.copyOf(rules);
			Objects.requireNonNull(span, "span");
		}

		public DslTable(String hitPolicy, List<DslTableInput> inputs, List<DslTableOutput> outputs,
				List<DslTableRule> rules, int line) {
			this(hitPolicy, inputs, outputs, rules, SourceSpan.point(line, 1));
		}

		public int line() {
			return span.startLine();
		}
	}

	public record DslTableInput(String expressionFeel, Optional<String> typeRef, Optional<String> label,
			Optional<FeelSourceMap> expressionSourceMap, SourceSpan span) {
		public DslTableInput {
			Objects.requireNonNull(expressionSourceMap, "expressionSourceMap");
			Objects.requireNonNull(span, "span");
		}

		public DslTableInput(String expressionFeel, Optional<String> typeRef, Optional<String> label) {
			this(expressionFeel, typeRef, label, Optional.empty(), SourceSpan.point(1, 1));
		}
	}

	public record DslTableOutput(Optional<String> name, Optional<String> typeRef, Optional<String> defaultFeel,
			Optional<FeelSourceMap> defaultSourceMap, SourceSpan span) {
		public DslTableOutput {
			Objects.requireNonNull(defaultSourceMap, "defaultSourceMap");
			Objects.requireNonNull(span, "span");
		}

		public DslTableOutput(Optional<String> name, Optional<String> typeRef, Optional<String> defaultFeel) {
			this(name, typeRef, defaultFeel, Optional.empty(), SourceSpan.point(1, 1));
		}
	}

	public record DslTableRule(List<String> inputEntries, List<String> outputEntries,
			List<FeelSourceMap> inputSourceMaps, List<FeelSourceMap> outputSourceMaps, SourceSpan span) {
		public DslTableRule {
			inputEntries = List.copyOf(inputEntries);
			outputEntries = List.copyOf(outputEntries);
			inputSourceMaps = List.copyOf(inputSourceMaps);
			outputSourceMaps = List.copyOf(outputSourceMaps);
			Objects.requireNonNull(span, "span");
		}

		public DslTableRule(List<String> inputEntries, List<String> outputEntries, int line) {
			this(inputEntries, outputEntries, List.of(), List.of(), SourceSpan.point(line, 1));
		}

		public int line() {
			return span.startLine();
		}
	}

	public record DslTestEntry(String name, String feelExpression, Optional<FeelSourceMap> expressionSourceMap,
			SourceSpan span) {
		public DslTestEntry {
			Objects.requireNonNull(expressionSourceMap, "expressionSourceMap");
			Objects.requireNonNull(span, "span");
		}

		public DslTestEntry(String name, String feelExpression, int line) {
			this(name, feelExpression, Optional.empty(), SourceSpan.point(line, 1));
		}

		public int line() {
			return span.startLine();
		}
	}

	public record DslTest(String name, List<DslTestEntry> givens, List<DslTestEntry> expects, SourceSpan span) {
		public DslTest {
			givens = List.copyOf(givens);
			expects = List.copyOf(expects);
			Objects.requireNonNull(span, "span");
		}

		public DslTest(String name, List<DslTestEntry> givens, List<DslTestEntry> expects, int line) {
			this(name, givens, expects, SourceSpan.point(line, 1));
		}

		public int line() {
			return span.startLine();
		}
	}
}
