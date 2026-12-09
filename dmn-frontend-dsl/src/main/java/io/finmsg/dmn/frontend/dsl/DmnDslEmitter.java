package io.finmsg.dmn.frontend.dsl;

import io.finmsg.dmn.frontend.dsl.DslModel.*;
import io.finmsg.dmn.model.*;
import java.util.*;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Emits canonical, formatter-normalized {@code .decision} DSL source from a
 * {@link Definitions} protobuf model (e.g., parsed from DMN 1.3/1.5/1.6 XML or
 * exported from portable DMNIR v1.0).
 */
public final class DmnDslEmitter {

	private static final Pattern SIMPLE_IDENT = Pattern.compile("[\\p{L}_][\\p{L}\\p{N}_]*");

	private DmnDslEmitter() {
	}

	/**
	 * Converts {@code definitions} into a {@link DslModel} AST and formats it
	 * canonically with {@link DmnDslFormatter}.
	 */
	public static String emit(Definitions definitions) {
		return emit(definitions, UnaryOperator.identity());
	}

	/**
	 * Converts {@code definitions} into canonical {@code .decision} DSL text,
	 * optionally rewriting import {@code locationUri} values (for example, from
	 * {@code .dmn} to {@code .decision} when converting a multi-model bundle).
	 */
	public static String emit(Definitions definitions, UnaryOperator<String> importLocationRewriter) {
		DslModel model = toDslModel(definitions, importLocationRewriter);
		return DmnDslFormatter.format(model);
	}

	/**
	 * Converts {@code definitions} into an immutable {@link DslModel} AST.
	 */
	public static DslModel toDslModel(Definitions definitions) {
		return toDslModel(definitions, UnaryOperator.identity());
	}

	public static DslModel toDslModel(Definitions definitions, UnaryOperator<String> importLocationRewriter) {
		Objects.requireNonNull(definitions, "definitions");
		UnaryOperator<String> rewriter = importLocationRewriter == null
				? UnaryOperator.identity()
				: importLocationRewriter;

		String modelName = firstNonBlank(definitions.getNode().getName(), definitions.getNode().getId(),
				"UnnamedModel");
		String namespace = firstNonBlank(definitions.getNamespace(), "urn:dmn:model");
		Optional<String> modelId = nonBlankOptional(definitions.getNode().getId());

		// 1. Imports
		List<DslImport> dslImports = new ArrayList<>();
		Map<String, String> namespaceToAlias = new LinkedHashMap<>();
		int importIdx = 0;
		for (Import imp : definitions.getImportsList()) {
			importIdx++;
			String alias = firstNonBlank(imp.getName(), imp.getNode().getName(), "Import" + importIdx);
			String impNs = firstNonBlank(imp.getNamespace(), "urn:dmn:import:" + importIdx);
			String rawLoc = firstNonBlank(imp.getLocationUri(), alias + ".decision");
			String loc = rewriter.apply(rawLoc);
			dslImports.add(new DslImport(alias, loc, impNs, SourceSpan.point(1, 1)));
			namespaceToAlias.putIfAbsent(impNs, alias);
		}

		// 2. ItemDefinitions -> DslType (lifting nested structures/collections when
		// needed)
		Map<String, String> localTypeRename = new LinkedHashMap<>();
		for (ItemDefinition item : definitions.getItemDefinitionsList()) {
			String rawName = firstNonBlank(item.getNode().getName(), item.getNode().getId(), "tItem");
			localTypeRename.put(rawName, sanitizeTypeName(rawName));
		}

		List<DslType> dslTypes = new ArrayList<>();
		Set<String> emittedTypeNames = new HashSet<>();
		for (ItemDefinition item : definitions.getItemDefinitionsList()) {
			String rawName = firstNonBlank(item.getNode().getName(), item.getNode().getId(), "tItem");
			String typeName = localTypeRename.getOrDefault(rawName, sanitizeTypeName(rawName));
			Optional<String> typeId = nonBlankOptional(item.getNode().getId());
			emitItemDefinition(item, typeName, typeId, namespace, namespaceToAlias, localTypeRename, dslTypes,
					emittedTypeNames);
		}

		// 3. Index local DRG elements by ID for requirement resolution
		Map<String, String> localIdToName = new LinkedHashMap<>();
		for (DrgElement elem : definitions.getDrgElementsList()) {
			switch (elem.getElementCase()) {
				case INPUT_DATA -> {
					InputData in = elem.getInputData();
					String name = firstNonBlank(in.getNode().getName(), in.getVariable().getNode().getName(),
							in.getNode().getId(), "Input");
					if (!in.getNode().getId().isBlank()) {
						localIdToName.put(in.getNode().getId(), name);
					}
				}
				case DECISION -> {
					Decision dec = elem.getDecision();
					String name = firstNonBlank(dec.getNode().getName(), dec.getVariable().getNode().getName(),
							dec.getNode().getId(), "Decision");
					if (!dec.getNode().getId().isBlank()) {
						localIdToName.put(dec.getNode().getId(), name);
					}
				}
				case BUSINESS_KNOWLEDGE_MODEL -> {
					BusinessKnowledgeModel bkm = elem.getBusinessKnowledgeModel();
					String name = firstNonBlank(bkm.getNode().getName(), bkm.getVariable().getNode().getName(),
							bkm.getNode().getId(), "Bkm");
					if (!bkm.getNode().getId().isBlank()) {
						localIdToName.put(bkm.getNode().getId(), name);
					}
				}
				default -> {
					// KnowledgeSource / DecisionService have no .decision DSL equivalent
				}
			}
		}

		// 4. DRG elements -> DslInput, DslBkm, DslDecision
		List<DslInput> dslInputs = new ArrayList<>();
		List<DslBkm> dslBkms = new ArrayList<>();
		List<DslDecision> dslDecisions = new ArrayList<>();

		for (DrgElement elem : definitions.getDrgElementsList()) {
			switch (elem.getElementCase()) {
				case INPUT_DATA -> {
					InputData in = elem.getInputData();
					String name = firstNonBlank(in.getNode().getName(), in.getVariable().getNode().getName(),
							in.getNode().getId(), "Input");
					Optional<String> id = nonBlankOptional(in.getNode().getId());
					String typeRef = formatTypeRef(in.getVariable().getType(), namespace, namespaceToAlias,
							localTypeRename, "Any");
					dslInputs.add(new DslInput(name, id, typeRef, SourceSpan.point(1, 1)));
				}
				case BUSINESS_KNOWLEDGE_MODEL -> {
					BusinessKnowledgeModel bkm = elem.getBusinessKnowledgeModel();
					String name = firstNonBlank(bkm.getNode().getName(), bkm.getVariable().getNode().getName(),
							bkm.getNode().getId(), "Bkm");
					Optional<String> id = nonBlankOptional(bkm.getNode().getId());
					String returnType = formatTypeRef(bkm.getVariable().getType(), namespace, namespaceToAlias,
							localTypeRename, "Any");
					List<DslParam> params = new ArrayList<>();
					if (bkm.hasFunction()) {
						int pIdx = 0;
						for (InformationItem param : bkm.getFunction().getFormalParametersList()) {
							pIdx++;
							String pName = firstNonBlank(param.getNode().getName(), "p" + pIdx);
							String pType = formatTypeRef(param.getType(), namespace, namespaceToAlias, localTypeRename,
									"Any");
							params.add(new DslParam(pName, pType));
						}
					}
					List<DslRef> uses = extractKnowledgeRefs(bkm.getKnowledgeRequirementsList(), localIdToName,
							namespaceToAlias);
					String bodyFeel = bkm.hasFunction() && bkm.getFunction().hasLogic()
							? normalizeInlineFeel(extractFeel(bkm.getFunction().getLogic()))
							: "null";
					if (bodyFeel.isBlank()) {
						bodyFeel = "null";
					}
					dslBkms.add(new DslBkm(name, id, params, returnType, uses, bodyFeel, Optional.empty(),
							SourceSpan.point(1, 1)));
				}
				case DECISION -> {
					Decision dec = elem.getDecision();
					String name = firstNonBlank(dec.getNode().getName(), dec.getVariable().getNode().getName(),
							dec.getNode().getId(), "Decision");
					Optional<String> id = nonBlankOptional(dec.getNode().getId());
					String typeRef = formatTypeRef(dec.getVariable().getType(), namespace, namespaceToAlias,
							localTypeRename, "Any");
					List<DslRef> requires = extractInfoRefs(dec.getInformationRequirementsList(), localIdToName,
							namespaceToAlias);
					List<DslRef> uses = extractKnowledgeRefs(dec.getKnowledgeRequirementsList(), localIdToName,
							namespaceToAlias);
					Optional<DslTable> table = Optional.empty();
					Optional<String> literalFeel = Optional.empty();
					if (dec.hasLogic()) {
						DecisionLogic logic = dec.getLogic();
						switch (logic.getTypeCase()) {
							case DECISION_TABLE -> {
								DslTable converted = convertTable(logic.getDecisionTable(), typeRef, namespace,
										namespaceToAlias, localTypeRename);
								if (converted != null) {
									table = Optional.of(converted);
								} else {
									literalFeel = Optional.of("null");
								}
							}
							case LITERAL_EXPRESSION -> {
								String expr = normalizeInlineFeel(extractFeel(logic.getLiteralExpression()));
								literalFeel = Optional.of(expr.isBlank() ? "null" : expr);
							}
							case BOXED_EXPRESSION -> {
								String expr = normalizeInlineFeel(extractBoxedExpression(logic.getBoxedExpression()));
								literalFeel = Optional.of(expr.isBlank() ? "null" : expr);
							}
							case INVOCATION -> {
								String expr = normalizeInlineFeel(extractInvocation(logic.getInvocation()));
								literalFeel = Optional.of(expr.isBlank() ? "null" : expr);
							}
							default -> literalFeel = Optional.of("null");
						}
					} else {
						literalFeel = Optional.of("null");
					}
					dslDecisions.add(new DslDecision(name, id, typeRef, requires, uses, literalFeel, Optional.empty(),
							table, SourceSpan.point(1, 1)));
				}
				default -> {
					// Skip KnowledgeSource / DecisionService
				}
			}
		}

		return new DslModel(modelName, namespace, modelId, dslImports, dslTypes, dslInputs, dslBkms, dslDecisions,
				List.of());
	}

	private static void emitItemDefinition(ItemDefinition item, String typeName, Optional<String> typeId,
			String modelNamespace, Map<String, String> namespaceToAlias, Map<String, String> localTypeRename,
			List<DslType> out, Set<String> emittedTypeNames) {
		if (!emittedTypeNames.add(typeName)) {
			return;
		}
		boolean hasComponents = item.getComponentsCount() > 0;
		if (hasComponents && item.getIsCollection()) {
			String elemTypeName = uniqueTypeName(typeName + "Item", emittedTypeNames);
			List<DslRecordField> fields = buildRecordFields(elemTypeName, item.getComponentsList(), modelNamespace,
					namespaceToAlias, localTypeRename, out, emittedTypeNames);
			out.add(new DslType(elemTypeName, Optional.empty(), TypeKind.RECORD, Optional.empty(), Optional.empty(),
					Optional.empty(), fields, SourceSpan.point(1, 1)));
			emittedTypeNames.add(elemTypeName);
			out.add(new DslType(typeName, typeId, TypeKind.COLLECTION, Optional.of(elemTypeName), Optional.empty(),
					Optional.empty(), List.of(), SourceSpan.point(1, 1)));
		} else if (hasComponents) {
			List<DslRecordField> fields = buildRecordFields(typeName, item.getComponentsList(), modelNamespace,
					namespaceToAlias, localTypeRename, out, emittedTypeNames);
			out.add(new DslType(typeName, typeId, TypeKind.RECORD, Optional.empty(), Optional.empty(), Optional.empty(),
					fields, SourceSpan.point(1, 1)));
		} else if (item.getIsCollection()) {
			String elemType = formatTypeRef(item.getType(), modelNamespace, namespaceToAlias, localTypeRename, "Any");
			out.add(new DslType(typeName, typeId, TypeKind.COLLECTION, Optional.of(elemType), Optional.empty(),
					Optional.empty(), List.of(), SourceSpan.point(1, 1)));
		} else {
			String baseType = formatTypeRef(item.getType(), modelNamespace, namespaceToAlias, localTypeRename, "Any");
			Optional<String> constraint = extractConstraint(item.getConstraint());
			out.add(new DslType(typeName, typeId, TypeKind.ALIAS, Optional.of(baseType), constraint, Optional.empty(),
					List.of(), SourceSpan.point(1, 1)));
		}
	}

	private static List<DslRecordField> buildRecordFields(String parentTypeName, List<ItemComponent> components,
			String modelNamespace, Map<String, String> namespaceToAlias, Map<String, String> localTypeRename,
			List<DslType> out, Set<String> emittedTypeNames) {
		List<DslRecordField> fields = new ArrayList<>();
		int idx = 0;
		for (ItemComponent comp : components) {
			idx++;
			String fieldName = firstNonBlank(comp.getNode().getName(), "field" + idx);
			Optional<String> constraint = extractConstraint(comp.getConstraint());
			String fieldTypeRef;
			if (comp.getComponentsCount() > 0) {
				String nestedRecordName = uniqueTypeName(parentTypeName + "_" + sanitizeTypeName(fieldName),
						emittedTypeNames);
				emittedTypeNames.add(nestedRecordName);
				List<DslRecordField> nestedFields = buildRecordFields(nestedRecordName, comp.getComponentsList(),
						modelNamespace, namespaceToAlias, localTypeRename, out, emittedTypeNames);
				out.add(new DslType(nestedRecordName, Optional.empty(), TypeKind.RECORD, Optional.empty(),
						Optional.empty(), Optional.empty(), nestedFields, SourceSpan.point(1, 1)));
				if (comp.getIsCollection()) {
					String nestedListName = uniqueTypeName(nestedRecordName + "List", emittedTypeNames);
					emittedTypeNames.add(nestedListName);
					out.add(new DslType(nestedListName, Optional.empty(), TypeKind.COLLECTION,
							Optional.of(nestedRecordName), Optional.empty(), Optional.empty(), List.of(),
							SourceSpan.point(1, 1)));
					fieldTypeRef = nestedListName;
				} else {
					fieldTypeRef = nestedRecordName;
				}
			} else if (comp.getIsCollection()) {
				String elemType = formatTypeRef(comp.getType(), modelNamespace, namespaceToAlias, localTypeRename,
						"Any");
				String listTypeName = uniqueTypeName(parentTypeName + "_" + sanitizeTypeName(fieldName) + "List",
						emittedTypeNames);
				emittedTypeNames.add(listTypeName);
				out.add(new DslType(listTypeName, Optional.empty(), TypeKind.COLLECTION, Optional.of(elemType),
						Optional.empty(), Optional.empty(), List.of(), SourceSpan.point(1, 1)));
				fieldTypeRef = listTypeName;
			} else {
				fieldTypeRef = formatTypeRef(comp.getType(), modelNamespace, namespaceToAlias, localTypeRename, "Any");
			}
			fields.add(
					new DslRecordField(fieldName, fieldTypeRef, constraint, Optional.empty(), SourceSpan.point(1, 1)));
		}
		return fields;
	}

	private static DslTable convertTable(DecisionTable table, String decisionTypeRef, String modelNamespace,
			Map<String, String> namespaceToAlias, Map<String, String> localTypeRename) {
		if (table.getRulesCount() == 0 || table.getInputsCount() == 0 || table.getOutputsCount() == 0) {
			return null;
		}
		String hitPolicy = formatHitPolicy(table.getHitPolicy());
		List<DslTableInput> inputs = new ArrayList<>();
		for (InputClause in : table.getInputsList()) {
			String expr = in.hasInputExpression() ? normalizeInlineFeel(extractFeel(in.getInputExpression())) : "";
			if (expr.isBlank()) {
				expr = firstNonBlank(in.getNode().getLabel(), in.getNode().getName(), "null");
			}
			Optional<String> typeRef = in.hasType()
					? Optional.of(formatTypeRef(in.getType(), modelNamespace, namespaceToAlias, localTypeRename, "Any"))
					: Optional.empty();
			Optional<String> label = nonBlankOptional(in.getNode().getLabel());
			inputs.add(new DslTableInput(expr, typeRef, label));
		}

		List<DslTableOutput> outputs = new ArrayList<>();
		boolean singleOutput = table.getOutputsCount() == 1;
		for (OutputClause out : table.getOutputsList()) {
			Optional<String> outName = nonBlankOptional(out.getNode().getName());
			String fallbackType = singleOutput ? decisionTypeRef : "Any";
			String outType = out.hasType()
					? formatTypeRef(out.getType(), modelNamespace, namespaceToAlias, localTypeRename, fallbackType)
					: fallbackType;
			Optional<String> defFeel = Optional.empty();
			if (out.hasDefaultOutputEntry()) {
				String rawDef = normalizeInlineFeel(extractExpressionNode(out.getDefaultOutputEntry()));
				if (!rawDef.isBlank()) {
					defFeel = Optional.of(rawDef);
				}
			}
			outputs.add(new DslTableOutput(outName, Optional.of(outType), defFeel));
		}

		List<DslTableRule> rules = new ArrayList<>();
		for (DecisionRule rule : table.getRulesList()) {
			List<String> inEntries = new ArrayList<>(inputs.size());
			for (int i = 0; i < inputs.size(); i++) {
				String text = i < rule.getInputEntriesCount()
						? normalizeInlineFeel(rule.getInputEntries(i).getText().getText())
						: "";
				inEntries.add(text.isBlank() ? "-" : text);
			}
			List<String> outEntries = new ArrayList<>(outputs.size());
			for (int i = 0; i < outputs.size(); i++) {
				String text = i < rule.getOutputEntriesCount()
						? normalizeInlineFeel(extractFeel(rule.getOutputEntries(i)))
						: "";
				outEntries.add(text.isBlank() ? "null" : text);
			}
			rules.add(new DslTableRule(inEntries, outEntries, List.of(), List.of(), SourceSpan.point(1, 1)));
		}

		return new DslTable(hitPolicy, inputs, outputs, rules, SourceSpan.point(1, 1));
	}

	private static String formatHitPolicy(HitPolicySpec spec) {
		if (spec == null) {
			return "unique";
		}
		return switch (spec.getPolicy()) {
			case HIT_POLICY_FIRST -> "first";
			case HIT_POLICY_PRIORITY -> "priority";
			case HIT_POLICY_ANY -> "any";
			case HIT_POLICY_RULE_ORDER -> "rule order";
			case HIT_POLICY_OUTPUT_ORDER -> "output order";
			case HIT_POLICY_COLLECT -> switch (spec.getAggregation()) {
				case AGGREGATION_SUM -> "collect sum";
				case AGGREGATION_MIN -> "collect min";
				case AGGREGATION_MAX -> "collect max";
				case AGGREGATION_COUNT -> "collect count";
				default -> "collect";
			};
			default -> "unique";
		};
	}

	private static List<DslRef> extractInfoRefs(List<InformationRequirement> reqs, Map<String, String> localIdToName,
			Map<String, String> namespaceToAlias) {
		List<DslRef> out = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		for (InformationRequirement req : reqs) {
			ElementReference ref = switch (req.getRequiredCase()) {
				case INPUT -> req.getInput();
				case DECISION -> req.getDecision();
				default -> null;
			};
			if (ref != null) {
				DslRef dslRef = resolveElementRef(ref.getHref(), localIdToName, namespaceToAlias);
				if (dslRef != null && seen.add(refKey(dslRef))) {
					out.add(dslRef);
				}
			}
		}
		return out;
	}

	private static List<DslRef> extractKnowledgeRefs(List<KnowledgeRequirement> reqs, Map<String, String> localIdToName,
			Map<String, String> namespaceToAlias) {
		List<DslRef> out = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		for (KnowledgeRequirement req : reqs) {
			if (req.hasRequiredKnowledge()) {
				DslRef dslRef = resolveElementRef(req.getRequiredKnowledge().getHref(), localIdToName,
						namespaceToAlias);
				if (dslRef != null && seen.add(refKey(dslRef))) {
					out.add(dslRef);
				}
			}
		}
		return out;
	}

	private static DslRef resolveElementRef(String href, Map<String, String> localIdToName,
			Map<String, String> namespaceToAlias) {
		if (href == null || href.isBlank()) {
			return null;
		}
		int hash = href.indexOf('#');
		if (hash == 0) {
			String id = href.substring(1);
			String name = localIdToName.get(id);
			if (name == null) {
				return null;
			}
			return new DslRef(Optional.empty(), name, Optional.empty());
		}
		if (hash > 0) {
			String ns = href.substring(0, hash);
			String id = href.substring(hash + 1);
			String alias = namespaceToAlias.get(ns);
			if (alias == null) {
				String localName = localIdToName.get(id);
				return localName == null ? null : new DslRef(Optional.empty(), localName, Optional.empty());
			}
			String safeId = sanitizeTypeName(id);
			return new DslRef(Optional.of(alias), id, Optional.of(safeId));
		}
		String name = localIdToName.get(href);
		return name == null ? null : new DslRef(Optional.empty(), name, Optional.empty());
	}

	private static String refKey(DslRef ref) {
		return ref.importAlias().orElse("") + "|" + ref.name() + "|" + ref.explicitElementId().orElse("");
	}

	private static String formatTypeRef(TypeReference type, String modelNamespace, Map<String, String> namespaceToAlias,
			Map<String, String> localTypeRename, String fallback) {
		if (type == null || type.getKindCase() == TypeReference.KindCase.KIND_NOT_SET) {
			return fallback;
		}
		return switch (type.getKindCase()) {
			case BUILTIN -> switch (type.getBuiltin()) {
				case BUILTIN_TYPE_ANY -> "Any";
				case BUILTIN_TYPE_NULL -> "Null";
				case BUILTIN_TYPE_NUMBER -> "number";
				case BUILTIN_TYPE_STRING -> "string";
				case BUILTIN_TYPE_BOOLEAN -> "boolean";
				case BUILTIN_TYPE_DATE -> "date";
				case BUILTIN_TYPE_TIME -> "time";
				case BUILTIN_TYPE_DATE_AND_TIME -> "date and time";
				case BUILTIN_TYPE_DURATION -> "duration";
				case BUILTIN_TYPE_YEARS_AND_MONTHS_DURATION -> "years and months duration";
				case BUILTIN_TYPE_DAYS_AND_TIME_DURATION -> "days and time duration";
				case BUILTIN_TYPE_RANGE -> "range";
				default -> fallback;
			};
			case NAMED -> {
				NamedTypeReference named = type.getNamed();
				String name = named.getName();
				if (name == null || name.isBlank()) {
					yield fallback;
				}
				String ns = named.getNamespace();
				if (ns != null && !ns.isBlank() && !ns.equals(modelNamespace)) {
					String alias = namespaceToAlias.get(ns);
					if (alias != null) {
						yield alias + "." + sanitizeTypeName(name);
					}
				}
				yield localTypeRename.getOrDefault(name, sanitizeTypeName(name));
			}
			case RANGE -> "range";
			default -> fallback;
		};
	}

	private static Optional<String> extractConstraint(TypeConstraint constraint) {
		if (constraint == null || !constraint.hasText()) {
			return Optional.empty();
		}
		String text = normalizeInlineFeel(constraint.getText().getText());
		return text.isBlank() ? Optional.empty() : Optional.of(text);
	}

	private static String extractFeel(Feel feel) {
		if (feel == null || !feel.hasText()) {
			return "";
		}
		return feel.getText().getText();
	}

	private static String extractExpressionNode(ExpressionNode node) {
		if (node == null || !node.hasText()) {
			return "";
		}
		return extractExpressionText(node.getText());
	}

	private static String extractExpressionText(ExpressionText expr) {
		if (expr == null) {
			return "";
		}
		return switch (expr.getTypeCase()) {
			case FEEL -> expr.getFeel().getText();
			case BOXED -> extractBoxedExpressionText(expr.getBoxed());
			default -> "";
		};
	}

	private static String extractBoxedExpression(BoxedExpression boxed) {
		if (boxed == null || !boxed.hasText()) {
			return "";
		}
		return extractBoxedExpressionText(boxed.getText());
	}

	private static String extractBoxedExpressionText(BoxedExpressionText boxed) {
		if (boxed == null) {
			return "";
		}
		return switch (boxed.getTypeCase()) {
			case CONTEXT -> {
				ContextText ctx = boxed.getContext();
				List<String> entries = new ArrayList<>();
				String finalResultExpr = null;
				for (ContextEntryText entry : ctx.getEntriesList()) {
					String val = normalizeInlineFeel(extractExpressionText(entry.getExpression()));
					if (val.isBlank()) {
						val = "null";
					}
					String varName = entry.hasVariable() ? entry.getVariable().getNode().getName() : "";
					if (varName == null || varName.isBlank()) {
						finalResultExpr = val;
					} else {
						entries.add(formatFeelContextKey(varName) + ": " + val);
					}
				}
				if (finalResultExpr != null) {
					entries.add("__result: " + finalResultExpr);
					yield "{ " + String.join(", ", entries) + " }.__result";
				}
				yield "{ " + String.join(", ", entries) + " }";
			}
			case LIST -> {
				List<String> elems = new ArrayList<>();
				for (ExpressionText el : boxed.getList().getElementsList()) {
					String val = normalizeInlineFeel(extractExpressionText(el));
					elems.add(val.isBlank() ? "null" : val);
				}
				yield "[ " + String.join(", ", elems) + " ]";
			}
			case RELATION -> {
				RelationText rel = boxed.getRelation();
				List<String> colNames = new ArrayList<>();
				int cIdx = 0;
				for (RelationColumnText col : rel.getColumnsList()) {
					cIdx++;
					colNames.add(firstNonBlank(col.getVariable().getNode().getName(), "col" + cIdx));
				}
				List<String> rows = new ArrayList<>();
				for (RelationRowText row : rel.getRowsList()) {
					List<String> cells = new ArrayList<>();
					for (int i = 0; i < colNames.size(); i++) {
						String val = i < row.getExpressionsCount()
								? normalizeInlineFeel(extractExpressionText(row.getExpressions(i)))
								: "null";
						cells.add(formatFeelContextKey(colNames.get(i)) + ": " + (val.isBlank() ? "null" : val));
					}
					rows.add("{ " + String.join(", ", cells) + " }");
				}
				yield "[ " + String.join(", ", rows) + " ]";
			}
			case FUNCTION_DEFINITION -> {
				FunctionDefinitionText fn = boxed.getFunctionDefinition();
				List<String> params = new ArrayList<>();
				int pIdx = 0;
				for (InformationItem p : fn.getParametersList()) {
					pIdx++;
					params.add(firstNonBlank(p.getNode().getName(), "p" + pIdx));
				}
				String body = normalizeInlineFeel(extractExpressionText(fn.getBody()));
				yield "function(" + String.join(", ", params) + ") " + (body.isBlank() ? "null" : body);
			}
			default -> "null";
		};
	}

	private static String extractInvocation(Invocation inv) {
		if (inv == null) {
			return "null";
		}
		String target = normalizeInlineFeel(extractFeel(inv.getExpression()));
		if (target.isBlank()) {
			return "null";
		}
		List<String> args = new ArrayList<>();
		for (Binding b : inv.getBindingsList()) {
			String val = normalizeInlineFeel(extractFeel(b.getExpression()));
			if (val.isBlank()) {
				val = "null";
			}
			if (b.getParameter() != null && !b.getParameter().isBlank()) {
				args.add(b.getParameter() + ": " + val);
			} else {
				args.add(val);
			}
		}
		return target + "(" + String.join(", ", args) + ")";
	}

	private static String formatFeelContextKey(String name) {
		if (SIMPLE_IDENT.matcher(name).matches()) {
			return name;
		}
		return "\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

	private static String sanitizeTypeName(String raw) {
		String trimmed = raw == null ? "" : raw.trim();
		if (trimmed.isEmpty()) {
			return "tItem";
		}
		if (SIMPLE_IDENT.matcher(trimmed).matches()) {
			return trimmed;
		}
		String cleaned = trimmed.replaceAll("[^\\p{L}\\p{N}_]+", "_").replaceAll("^_+|_+$", "");
		if (cleaned.isEmpty() || Character.isDigit(cleaned.charAt(0))) {
			cleaned = "t_" + cleaned;
		}
		return cleaned;
	}

	private static String uniqueTypeName(String base, Set<String> used) {
		String candidate = sanitizeTypeName(base);
		if (!used.contains(candidate)) {
			return candidate;
		}
		int n = 2;
		while (used.contains(candidate + n)) {
			n++;
		}
		return candidate + n;
	}

	private static String normalizeInlineFeel(String raw) {
		if (raw == null) {
			return "";
		}
		String[] lines = raw.split("\\r\\n|\\r|\\n");
		StringBuilder sb = new StringBuilder();
		for (String line : lines) {
			String trimmed = line.trim();
			if (!trimmed.isEmpty()) {
				if (!sb.isEmpty()) {
					sb.append(' ');
				}
				sb.append(trimmed);
			}
		}
		return sb.toString();
	}

	private static Optional<String> nonBlankOptional(String value) {
		return value == null || value.isBlank() ? Optional.empty() : Optional.of(value.trim());
	}

	private static String firstNonBlank(String... values) {
		for (String v : values) {
			if (v != null && !v.isBlank()) {
				return v.trim();
			}
		}
		return "";
	}
}
