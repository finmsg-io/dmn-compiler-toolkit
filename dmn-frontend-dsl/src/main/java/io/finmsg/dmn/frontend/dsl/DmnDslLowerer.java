package io.finmsg.dmn.frontend.dsl;

import io.finmsg.dmn.frontend.dsl.DslModel.*;
import io.finmsg.dmn.model.*;
import java.util.*;

/**
 * Lowers a parsed {@link DslModel} into the canonical {@link Definitions}
 * protobuf model targeting DMN 1.6 by default, preserving exact
 * {@link SourceSpan} and {@link FeelSourceMap} provenance for diagnostics.
 */
final class DmnDslLowerer {

	static final String DMN_1_6_NAMESPACE = "https://www.omg.org/spec/DMN/20240513/MODEL/";

	record LoweredDsl(Definitions definitions, FeelSourceMap.DocumentMap sourceMap) {
	}

	private DmnDslLowerer() {
	}

	static Definitions lower(DslModel model) {
		return lowerInternal(model, false).definitions();
	}

	static LoweredDsl lowerWithSourceMap(DslModel model) {
		return lowerInternal(model, true);
	}

	private static LoweredDsl lowerInternal(DslModel model, boolean includeSourceLocations) {
		List<DmnDslDiagnostic> diagnostics = new ArrayList<>();
		Map<String, FeelSourceMap> feelMaps = new LinkedHashMap<>();
		Map<String, SourceSpan> elementSpans = new LinkedHashMap<>();
		List<SourceSpan> importSpans = new ArrayList<>();

		Map<String, String> importNamespaces = new LinkedHashMap<>();
		for (DslImport imp : model.imports()) {
			importSpans.add(imp.span());
			if (importNamespaces.put(imp.alias(), imp.namespace()) != null) {
				diagnostics.add(new DmnDslDiagnostic("DSL-DUPLICATE-IMPORT", imp.span(),
						"Duplicate import alias '" + imp.alias() + "'."));
			}
		}

		Set<String> usedIds = new HashSet<>();
		String modelId = model.id().orElseGet(() -> slug("model", model.name()));
		usedIds.add(modelId);

		Map<String, String> inputIds = new LinkedHashMap<>();
		Map<String, String> decisionIds = new LinkedHashMap<>();
		Map<String, String> bkmIds = new LinkedHashMap<>();

		for (DslInput input : model.inputs()) {
			String id = input.id().orElseGet(() -> slug("input", input.name()));
			if (!usedIds.add(id)) {
				diagnostics.add(new DmnDslDiagnostic("DSL-DUPLICATE-ID", input.span(), "Duplicate element ID: " + id));
			}
			inputIds.put(input.name(), id);
		}
		for (DslBkm bkm : model.bkms()) {
			String id = bkm.id().orElseGet(() -> slug("bkm", bkm.name()));
			if (!usedIds.add(id)) {
				diagnostics.add(new DmnDslDiagnostic("DSL-DUPLICATE-ID", bkm.span(), "Duplicate element ID: " + id));
			}
			bkmIds.put(bkm.name(), id);
		}
		for (DslDecision decision : model.decisions()) {
			String id = decision.id().orElseGet(() -> slug("decision", decision.name()));
			if (!usedIds.add(id)) {
				diagnostics
						.add(new DmnDslDiagnostic("DSL-DUPLICATE-ID", decision.span(), "Duplicate element ID: " + id));
			}
			decisionIds.put(decision.name(), id);
		}

		Definitions.Builder definitions = Definitions.newBuilder()
				.setNode(node(modelId, model.name(), model.span(), includeSourceLocations))
				.setNamespace(model.namespace()).setModelNamespaceUri(DMN_1_6_NAMESPACE);

		for (DslImport imp : model.imports()) {
			definitions.addImports(Import.newBuilder().setName(imp.alias()).setNamespace(imp.namespace())
					.setLocationUri(imp.locationUri()).setImportType(DMN_1_6_NAMESPACE));
		}

		for (DslType type : model.types()) {
			String typeId = type.id().orElseGet(() -> slug("type", type.name()));
			if (!usedIds.add(typeId)) {
				diagnostics.add(new DmnDslDiagnostic("DSL-DUPLICATE-ID", type.span(), "Duplicate type ID: " + typeId));
			}
			String typePath = "itemDefinition[" + type.name() + "]";
			elementSpans.put(typePath, type.span());
			ItemDefinition.Builder item = ItemDefinition.newBuilder()
					.setNode(node(typeId, type.name(), type.span(), includeSourceLocations));
			switch (type.kind()) {
				case RECORD -> {
					for (DslRecordField field : type.fields()) {
						String fieldPath = typePath + ".component[" + field.name() + "]";
						elementSpans.put(fieldPath, field.span());
						ItemComponent.Builder comp = ItemComponent.newBuilder()
								.setNode(namedNode(field.name(), field.span(), includeSourceLocations))
								.setType(typeRef(field.typeRef(), importNamespaces, model.namespace()));
						field.constraint()
								.ifPresent(c -> comp.setConstraint(TypeConstraint.newBuilder().setText(feelText(c))));
						field.constraintSourceMap().ifPresent(m -> feelMaps.put(fieldPath + ".typeConstraint", m));
						item.addComponents(comp);
					}
				}
				case COLLECTION -> {
					item.setIsCollection(true);
					item.setType(typeRef(type.elementOrBaseType().orElseThrow(), importNamespaces, model.namespace()));
				}
				case ALIAS -> {
					item.setType(typeRef(type.elementOrBaseType().orElseThrow(), importNamespaces, model.namespace()));
					type.constraint()
							.ifPresent(c -> item.setConstraint(TypeConstraint.newBuilder().setText(feelText(c))));
					type.constraintSourceMap().ifPresent(m -> feelMaps.put(typePath + ".typeConstraint", m));
				}
			}
			definitions.addItemDefinitions(item);
		}

		for (DslInput input : model.inputs()) {
			String id = inputIds.get(input.name());
			elementSpans.put("drgElement[" + input.name() + "]", input.span());
			definitions.addDrgElements(DrgElement.newBuilder().setInputData(
					InputData.newBuilder().setNode(node(id, input.name(), input.span(), includeSourceLocations))
							.setVariable(InformationItem.newBuilder()
									.setNode(namedNode(input.name(), input.span(), includeSourceLocations))
									.setType(typeRef(input.typeRef(), importNamespaces, model.namespace())))));
		}

		for (DslBkm bkm : model.bkms()) {
			String id = bkmIds.get(bkm.name());
			String bkmPath = "drgElement[" + bkm.name() + "]";
			elementSpans.put(bkmPath, bkm.span());
			bkm.bodySourceMap().ifPresent(m -> feelMaps.put(bkmPath + ".functionDefinition.logic", m));
			FunctionDefinition.Builder fn = FunctionDefinition.newBuilder().setKind(FunctionKind.FUNCTION_KIND_FEEL);
			for (DslParam param : bkm.parameters()) {
				fn.addFormalParameters(InformationItem.newBuilder()
						.setNode(namedNode(param.name(), param.span(), includeSourceLocations))
						.setType(typeRef(param.typeRef(), importNamespaces, model.namespace())));
			}
			fn.setLogic(Feel.newBuilder().setText(feelText(bkm.bodyFeel())));

			BusinessKnowledgeModel.Builder bkmBuilder = BusinessKnowledgeModel.newBuilder()
					.setNode(node(id, bkm.name(), bkm.span(), includeSourceLocations))
					.setVariable(InformationItem.newBuilder()
							.setNode(namedNode(bkm.name(), bkm.span(), includeSourceLocations))
							.setType(typeRef(bkm.returnType(), importNamespaces, model.namespace())))
					.setFunction(fn);
			for (DslRef ref : bkm.uses()) {
				ElementReference elemRef = resolveKnowledgeRef(ref, bkmIds, importNamespaces, diagnostics);
				if (elemRef != null) {
					bkmBuilder
							.addKnowledgeRequirements(KnowledgeRequirement.newBuilder().setRequiredKnowledge(elemRef));
				}
			}
			definitions.addDrgElements(DrgElement.newBuilder().setBusinessKnowledgeModel(bkmBuilder));
		}

		for (DslDecision decision : model.decisions()) {
			String id = decisionIds.get(decision.name());
			String decPath = "drgElement[" + decision.name() + "]";
			elementSpans.put(decPath, decision.span());
			Decision.Builder decBuilder = Decision.newBuilder()
					.setNode(node(id, decision.name(), decision.span(), includeSourceLocations))
					.setVariable(InformationItem.newBuilder()
							.setNode(namedNode(decision.name(), decision.span(), includeSourceLocations))
							.setType(typeRef(decision.typeRef(), importNamespaces, model.namespace())));

			for (DslRef ref : decision.requires()) {
				addRequirement(decBuilder, ref, inputIds, decisionIds, bkmIds, importNamespaces, diagnostics);
			}
			for (DslRef ref : decision.uses()) {
				ElementReference elemRef = resolveKnowledgeRef(ref, bkmIds, importNamespaces, diagnostics);
				if (elemRef != null) {
					decBuilder
							.addKnowledgeRequirements(KnowledgeRequirement.newBuilder().setRequiredKnowledge(elemRef));
				}
			}

			DecisionLogic.Builder logic = DecisionLogic.newBuilder();
			if (decision.table().isPresent()) {
				logic.setDecisionTable(
						lowerTable(decision.table().get(), decPath + ".logic.decisionTable", importNamespaces,
								model.namespace(), includeSourceLocations, feelMaps, elementSpans, diagnostics));
			} else {
				decision.literalSourceMap().ifPresent(m -> feelMaps.put(decPath + ".logic.literalExpression", m));
				logic.setLiteralExpression(Feel.newBuilder().setText(feelText(decision.literalFeel().orElseThrow())));
			}
			decBuilder.setLogic(logic);
			definitions.addDrgElements(DrgElement.newBuilder().setDecision(decBuilder));
		}

		if (!diagnostics.isEmpty()) {
			throw new DmnDslParseException(diagnostics);
		}
		SourceLineIndex lineIndex = model.lineIndex().orElseGet(() -> new SourceLineIndex(""));
		return new LoweredDsl(definitions.build(),
				new FeelSourceMap.DocumentMap(lineIndex, feelMaps, elementSpans, importSpans));
	}

	private static DecisionTable lowerTable(DslTable source, String tablePath, Map<String, String> importNamespaces,
			String modelNamespace, boolean includeSourceLocations, Map<String, FeelSourceMap> feelMaps,
			Map<String, SourceSpan> elementSpans, List<DmnDslDiagnostic> diagnostics) {
		elementSpans.put(tablePath, source.span());
		HitPolicySpec.Builder hp = HitPolicySpec.newBuilder();
		String normalized = source.hitPolicy().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
		switch (normalized) {
			case "unique" -> hp.setPolicy(HitPolicy.HIT_POLICY_UNIQUE);
			case "first" -> hp.setPolicy(HitPolicy.HIT_POLICY_FIRST);
			case "priority" -> hp.setPolicy(HitPolicy.HIT_POLICY_PRIORITY);
			case "any" -> hp.setPolicy(HitPolicy.HIT_POLICY_ANY);
			case "rule order" -> hp.setPolicy(HitPolicy.HIT_POLICY_RULE_ORDER);
			case "output order" -> hp.setPolicy(HitPolicy.HIT_POLICY_OUTPUT_ORDER);
			case "collect" -> hp.setPolicy(HitPolicy.HIT_POLICY_COLLECT);
			case "collect sum" ->
				hp.setPolicy(HitPolicy.HIT_POLICY_COLLECT).setAggregation(Aggregation.AGGREGATION_SUM);
			case "collect min" ->
				hp.setPolicy(HitPolicy.HIT_POLICY_COLLECT).setAggregation(Aggregation.AGGREGATION_MIN);
			case "collect max" ->
				hp.setPolicy(HitPolicy.HIT_POLICY_COLLECT).setAggregation(Aggregation.AGGREGATION_MAX);
			case "collect count" ->
				hp.setPolicy(HitPolicy.HIT_POLICY_COLLECT).setAggregation(Aggregation.AGGREGATION_COUNT);
			default -> diagnostics.add(new DmnDslDiagnostic("DSL-HIT-POLICY", source.span(),
					"Unknown decision table hit policy: '" + source.hitPolicy() + "'."));
		}

		DecisionTable.Builder table = DecisionTable.newBuilder().setHitPolicy(hp);
		if (includeSourceLocations) {
			table.setNode(Node.newBuilder().setSourceLocation(sourceLocation(source.span())));
		}
		for (int i = 0; i < source.inputs().size(); i++) {
			DslTableInput inCol = source.inputs().get(i);
			String colPath = tablePath + ".input[" + i + "]";
			elementSpans.put(colPath, inCol.span());
			inCol.expressionSourceMap().ifPresent(m -> feelMaps.put(colPath + ".inputExpression", m));
			InputClause.Builder clause = InputClause.newBuilder()
					.setInputExpression(Feel.newBuilder().setText(feelText(inCol.expressionFeel())));
			if (includeSourceLocations || inCol.label().isPresent()) {
				Node.Builder colNode = Node.newBuilder();
				if (includeSourceLocations) {
					colNode.setSourceLocation(sourceLocation(inCol.span()));
				}
				inCol.label().ifPresent(colNode::setLabel);
				clause.setNode(colNode);
			}
			inCol.typeRef().ifPresent(t -> clause.setType(typeRef(t, importNamespaces, modelNamespace)));
			table.addInputs(clause);
		}
		for (int i = 0; i < source.outputs().size(); i++) {
			DslTableOutput outCol = source.outputs().get(i);
			String colPath = tablePath + ".output[" + i + "]";
			elementSpans.put(colPath, outCol.span());
			outCol.defaultSourceMap().ifPresent(m -> feelMaps.put(colPath + ".defaultOutputEntry", m));
			OutputClause.Builder clause = OutputClause.newBuilder();
			if (includeSourceLocations || outCol.name().isPresent()) {
				Node.Builder colNode = Node.newBuilder();
				if (includeSourceLocations) {
					colNode.setSourceLocation(sourceLocation(outCol.span()));
				}
				outCol.name().ifPresent(colNode::setName);
				clause.setNode(colNode);
			}
			outCol.typeRef().ifPresent(t -> clause.setType(typeRef(t, importNamespaces, modelNamespace)));
			outCol.defaultFeel().ifPresent(d -> clause.setDefaultOutputEntry(
					ExpressionNode.newBuilder().setText(ExpressionText.newBuilder().setFeel(feelText(d)))));
			table.addOutputs(clause);
		}
		int index = 0;
		for (DslTableRule rule : source.rules()) {
			int ruleIdx = index++;
			String rulePath = tablePath + ".rule[" + ruleIdx + "]";
			elementSpans.put(rulePath, rule.span());
			DecisionRule.Builder ruleBuilder = DecisionRule.newBuilder().setRuleIndex(ruleIdx);
			if (includeSourceLocations) {
				ruleBuilder.setNode(Node.newBuilder().setSourceLocation(sourceLocation(rule.span())));
			}
			for (int i = 0; i < rule.inputEntries().size(); i++) {
				if (i < rule.inputSourceMaps().size()) {
					feelMaps.put(rulePath + ".inputEntry[" + i + "]", rule.inputSourceMaps().get(i));
				}
				ruleBuilder.addInputEntries(UnaryTest.newBuilder().setText(feelText(rule.inputEntries().get(i))));
			}
			for (int i = 0; i < rule.outputEntries().size(); i++) {
				if (i < rule.outputSourceMaps().size()) {
					feelMaps.put(rulePath + ".outputEntry[" + i + "]", rule.outputSourceMaps().get(i));
				}
				ruleBuilder.addOutputEntries(Feel.newBuilder().setText(feelText(rule.outputEntries().get(i))));
			}
			table.addRules(ruleBuilder);
		}
		return table.build();
	}

	private static void addRequirement(Decision.Builder decision, DslRef ref, Map<String, String> inputIds,
			Map<String, String> decisionIds, Map<String, String> bkmIds, Map<String, String> importNamespaces,
			List<DmnDslDiagnostic> diagnostics) {
		if (ref.importAlias().isPresent()) {
			String alias = ref.importAlias().get();
			String ns = importNamespaces.get(alias);
			if (ns == null) {
				diagnostics.add(new DmnDslDiagnostic("DSL-UNKNOWN-IMPORT", ref.span(),
						"Unknown import alias '" + alias + "' in requires clause."));
				return;
			}
			String elemId = ref.explicitElementId().orElseGet(() -> slug("decision", ref.name()));
			ElementReference elemRef = ElementReference.newBuilder().setHref(ns + "#" + elemId).build();
			if (elemId.startsWith("input_")) {
				decision.addInformationRequirements(InformationRequirement.newBuilder().setInput(elemRef));
			} else if (elemId.startsWith("bkm_")) {
				decision.addKnowledgeRequirements(KnowledgeRequirement.newBuilder().setRequiredKnowledge(elemRef));
			} else {
				decision.addInformationRequirements(InformationRequirement.newBuilder().setDecision(elemRef));
			}
			return;
		}
		String inputId = inputIds.get(ref.name());
		if (inputId != null) {
			decision.addInformationRequirements(
					InformationRequirement.newBuilder().setInput(ElementReference.newBuilder().setHref("#" + inputId)));
			return;
		}
		String decId = decisionIds.get(ref.name());
		if (decId != null) {
			decision.addInformationRequirements(InformationRequirement.newBuilder()
					.setDecision(ElementReference.newBuilder().setHref("#" + decId)));
			return;
		}
		String bkmId = bkmIds.get(ref.name());
		if (bkmId != null) {
			decision.addKnowledgeRequirements(KnowledgeRequirement.newBuilder()
					.setRequiredKnowledge(ElementReference.newBuilder().setHref("#" + bkmId)));
			return;
		}
		diagnostics.add(
				new DmnDslDiagnostic("DSL-UNKNOWN-REF", ref.span(), "Unknown local requirement '" + ref.name() + "'."));
	}

	private static ElementReference resolveKnowledgeRef(DslRef ref, Map<String, String> bkmIds,
			Map<String, String> importNamespaces, List<DmnDslDiagnostic> diagnostics) {
		if (ref.importAlias().isPresent()) {
			String alias = ref.importAlias().get();
			String ns = importNamespaces.get(alias);
			if (ns == null) {
				diagnostics.add(new DmnDslDiagnostic("DSL-UNKNOWN-IMPORT", ref.span(),
						"Unknown import alias '" + alias + "' in uses clause."));
				return null;
			}
			String elemId = ref.explicitElementId().orElseGet(() -> slug("bkm", ref.name()));
			return ElementReference.newBuilder().setHref(ns + "#" + elemId).build();
		}
		String bkmId = bkmIds.get(ref.name());
		if (bkmId == null) {
			diagnostics.add(new DmnDslDiagnostic("DSL-UNKNOWN-BKM", ref.span(),
					"Unknown local BKM '" + ref.name() + "' in uses clause."));
			return null;
		}
		return ElementReference.newBuilder().setHref("#" + bkmId).build();
	}

	private static Node node(String id, String name, SourceSpan span, boolean includeSourceLocations) {
		Node.Builder builder = Node.newBuilder().setId(id).setName(name);
		if (includeSourceLocations) {
			builder.setSourceLocation(sourceLocation(span));
		}
		return builder.build();
	}

	private static Node namedNode(String name, SourceSpan span, boolean includeSourceLocations) {
		Node.Builder builder = Node.newBuilder().setName(name);
		if (includeSourceLocations) {
			builder.setSourceLocation(sourceLocation(span));
		}
		return builder.build();
	}

	private static SourceLocation sourceLocation(SourceSpan span) {
		return SourceLocation.newBuilder().setLine(span.startLine()).setColumn(span.startColumn())
				.setOffset(span.startOffset()).setLength(Math.max(0, span.endOffset() - span.startOffset())).build();
	}

	private static TypeReference typeRef(String raw, Map<String, String> importNamespaces, String modelNamespace) {
		String trimmed = raw.trim();
		BuiltinType builtin = switch (trimmed) {
			case "Any" -> BuiltinType.BUILTIN_TYPE_ANY;
			case "Null" -> BuiltinType.BUILTIN_TYPE_NULL;
			case "number" -> BuiltinType.BUILTIN_TYPE_NUMBER;
			case "string" -> BuiltinType.BUILTIN_TYPE_STRING;
			case "boolean" -> BuiltinType.BUILTIN_TYPE_BOOLEAN;
			case "date" -> BuiltinType.BUILTIN_TYPE_DATE;
			case "time" -> BuiltinType.BUILTIN_TYPE_TIME;
			case "date and time" -> BuiltinType.BUILTIN_TYPE_DATE_AND_TIME;
			case "duration" -> BuiltinType.BUILTIN_TYPE_DURATION;
			case "years and months duration" -> BuiltinType.BUILTIN_TYPE_YEARS_AND_MONTHS_DURATION;
			case "days and time duration" -> BuiltinType.BUILTIN_TYPE_DAYS_AND_TIME_DURATION;
			case "range" -> BuiltinType.BUILTIN_TYPE_RANGE;
			default -> null;
		};
		if (builtin != null) {
			return TypeReference.newBuilder().setBuiltin(builtin).build();
		}
		int dot = trimmed.indexOf('.');
		if (dot > 0) {
			String alias = trimmed.substring(0, dot).trim();
			String name = trimmed.substring(dot + 1).trim();
			String ns = importNamespaces.get(alias);
			if (ns == null) {
				throw new DmnDslParseException(new DmnDslDiagnostic("DSL-UNKNOWN-IMPORT", SourceSpan.point(1, 1, 0),
						"Unknown import alias '" + alias + "' in type reference '" + trimmed + "'"));
			}
			return TypeReference.newBuilder().setNamed(NamedTypeReference.newBuilder().setNamespace(ns).setName(name))
					.build();
		}
		return TypeReference.newBuilder()
				.setNamed(NamedTypeReference.newBuilder().setNamespace(modelNamespace).setName(trimmed)).build();
	}

	private static FeelText feelText(String text) {
		return FeelText.newBuilder().setText(text).build();
	}

	static String slug(String prefix, String name) {
		String cleaned = name.replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_+|_+$", "");
		if (cleaned.isEmpty()) {
			cleaned = "unnamed";
		}
		return prefix + "_" + cleaned;
	}
}
