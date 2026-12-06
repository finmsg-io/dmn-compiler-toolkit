package io.finmsg.dmn.lsp;

import io.finmsg.dmn.frontend.dsl.DslModel;
import io.finmsg.dmn.frontend.dsl.SourceLineIndex;
import io.finmsg.dmn.frontend.dsl.SourceSpan;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Pure-Java symbol resolution, hover formatting, cross-file go-to-definition,
 * and one-way read-only DRG graph construction for {@link DmnLspWorkspace}.
 */
final class DmnLspSymbolIndex {

	record ResolvedModel(String uri, String text, DslModel model, SourceLineIndex lineIndex) {
	}

	private record CursorToken(String token, int startCol, int endCol, String qualifier, String memberAfterDot,
			boolean cursorOnQualifier, String quotedString) {
	}

	private static final Map<String, String> BUILTIN_TYPE_DOCS = Map.ofEntries(
			Map.entry("number", "Built-in FEEL exact decimal number (`IEEE 754R DECIMAL128`)."),
			Map.entry("string", "Built-in FEEL UTF-8 Unicode text string."),
			Map.entry("boolean", "Built-in FEEL three-valued boolean (`true`, `false`, `null`)."),
			Map.entry("date", "Built-in FEEL ISO-8601 calendar date (`YYYY-MM-DD`)."),
			Map.entry("time", "Built-in FEEL ISO-8601 time of day (local, offset, or zoned)."),
			Map.entry("date and time", "Built-in FEEL ISO-8601 date and time."),
			Map.entry("duration", "Built-in FEEL ISO-8601 duration."),
			Map.entry("years and months duration", "Built-in FEEL years-and-months duration."),
			Map.entry("days and time duration", "Built-in FEEL days-and-time duration."),
			Map.entry("Any", "Built-in FEEL top type accepting any value."));

	private DmnLspSymbolIndex() {
	}

	static Optional<DmnLspWorkspace.HoverResult> hover(ResolvedModel root, Map<String, ResolvedModel> importsByAlias,
			int line0, int utf16Char0) {
		String lineText = extractLine(root.text(), line0);
		if (lineText.isEmpty()) {
			return Optional.empty();
		}
		CursorToken ct = extractCursorToken(lineText, utf16Char0);
		if (ct == null || ct.token().isEmpty()) {
			return Optional.empty();
		}
		SourceSpan.LspRange tokenRange = new SourceSpan.LspRange(line0, ct.startCol(), line0, ct.endCol());

		// 1. Qualified expression `Qualifier.Member`
		if (ct.qualifier() != null && ct.memberAfterDot() != null) {
			if (ct.cursorOnQualifier()) {
				// Hovering on the left side (`DQ` or `Payment`)
				Optional<String> md = describeUnqualified(root, importsByAlias, ct.qualifier(), line0);
				return md.map(s -> new DmnLspWorkspace.HoverResult(s, tokenRange));
			} else {
				// Hovering on the right side (`IsNonEmpty` in `DQ.IsNonEmpty` or `Amount` in
				// `Payment.Amount`)
				ResolvedModel imported = importsByAlias.get(ct.qualifier());
				if (imported != null) {
					Optional<String> md = describeImportedMember(ct.qualifier(), imported, ct.memberAfterDot());
					if (md.isPresent()) {
						return Optional.of(new DmnLspWorkspace.HoverResult(md.get(), tokenRange));
					}
				}
				Optional<String> fieldMd = describeRecordFieldAccess(root, importsByAlias, ct.qualifier(),
						ct.memberAfterDot(), line0);
				if (fieldMd.isPresent()) {
					return Optional.of(new DmnLspWorkspace.HoverResult(fieldMd.get(), tokenRange));
				}
			}
		}

		// 2. Unqualified symbol in local scope (including BKM parameter, record field
		// declaration, type, input, decision, BKM, import alias, or built-in type)
		Optional<String> md = describeUnqualified(root, importsByAlias, ct.token(), line0);
		return md.map(s -> new DmnLspWorkspace.HoverResult(s, tokenRange));
	}

	static Optional<DmnLspWorkspace.LspLocation> definition(ResolvedModel root,
			Map<String, ResolvedModel> importsByAlias, int line0, int utf16Char0) {
		String lineText = extractLine(root.text(), line0);
		if (lineText.isEmpty()) {
			return Optional.empty();
		}
		CursorToken ct = extractCursorToken(lineText, utf16Char0);

		// 0. Cursor inside `"location.decision"` on an `import ... from "..."` line
		if (ct != null && ct.quotedString() != null && lineText.trim().startsWith("import ")) {
			for (DslModel.DslImport imp : root.model().imports()) {
				if (imp.locationUri().equals(ct.quotedString())) {
					ResolvedModel target = importsByAlias.get(imp.alias());
					if (target != null) {
						return Optional.of(new DmnLspWorkspace.LspLocation(target.uri(),
								target.lineIndex().toLspRange(target.model().modelDeclSpan())));
					}
					return Optional
							.of(new DmnLspWorkspace.LspLocation(root.uri(), root.lineIndex().toLspRange(imp.span())));
				}
			}
		}

		if (ct == null || ct.token().isEmpty()) {
			return Optional.empty();
		}

		// 1. Qualified `Qualifier.Member`
		if (ct.qualifier() != null && ct.memberAfterDot() != null) {
			if (ct.cursorOnQualifier()) {
				return locateUnqualified(root, importsByAlias, ct.qualifier(), line0);
			}
			// Imported symbol: `DQ.IsNonEmpty`
			ResolvedModel imported = importsByAlias.get(ct.qualifier());
			if (imported != null) {
				Optional<DmnLspWorkspace.LspLocation> loc = locateMemberInModel(imported, ct.memberAfterDot());
				if (loc.isPresent()) {
					return loc;
				}
			}
			// Record field: `Payment.Amount`
			Optional<DmnLspWorkspace.LspLocation> fieldLoc = locateRecordFieldAccess(root, importsByAlias,
					ct.qualifier(), ct.memberAfterDot(), line0);
			if (fieldLoc.isPresent()) {
				return fieldLoc;
			}
		}

		// 2. Unqualified symbol
		return locateUnqualified(root, importsByAlias, ct.token(), line0);
	}

	static DmnLspWorkspace.DrgGraph buildDrgGraph(ResolvedModel root, Map<String, ResolvedModel> importsByAlias,
			boolean stale) {
		DslModel model = root.model();
		Map<String, DmnLspWorkspace.DrgNode> nodesById = new LinkedHashMap<>();
		List<DmnLspWorkspace.DrgEdge> edges = new ArrayList<>();
		Set<String> edgeKeys = new LinkedHashSet<>();

		// 1. Local inputs
		for (DslModel.DslInput in : model.inputs()) {
			String id = "input:" + in.name();
			nodesById.put(id, new DmnLspWorkspace.DrgNode(id, in.name(), "input", in.typeRef(), null, root.uri(),
					root.lineIndex().toLspRange(in.span())));
		}

		// 2. Local BKMs
		for (DslModel.DslBkm bkm : model.bkms()) {
			String id = "bkm:" + bkm.name();
			nodesById.put(id, new DmnLspWorkspace.DrgNode(id, bkm.name(), "bkm", bkm.returnType(), null, root.uri(),
					root.lineIndex().toLspRange(bkm.span())));
		}

		// 3. Local decisions
		for (DslModel.DslDecision dec : model.decisions()) {
			String id = "decision:" + dec.name();
			nodesById.put(id, new DmnLspWorkspace.DrgNode(id, dec.name(), "decision", dec.typeRef(), null, root.uri(),
					root.lineIndex().toLspRange(dec.span())));
		}

		// 4. Edges from BKM `uses`
		for (DslModel.DslBkm bkm : model.bkms()) {
			String toId = "bkm:" + bkm.name();
			for (DslModel.DslRef ref : bkm.uses()) {
				String fromId = ensureRefNode(ref, "bkm", root, importsByAlias, nodesById);
				addEdge(edges, edgeKeys, fromId, toId, "knowledge");
			}
		}

		// 5. Edges from Decision `requires` and `uses`
		for (DslModel.DslDecision dec : model.decisions()) {
			String toId = "decision:" + dec.name();
			for (DslModel.DslRef ref : dec.requires()) {
				String fromId = ensureRefNode(ref, "information", root, importsByAlias, nodesById);
				addEdge(edges, edgeKeys, fromId, toId, "information");
			}
			for (DslModel.DslRef ref : dec.uses()) {
				String fromId = ensureRefNode(ref, "bkm", root, importsByAlias, nodesById);
				addEdge(edges, edgeKeys, fromId, toId, "knowledge");
			}
		}

		List<DmnLspWorkspace.DrgNode> nodeList = List.copyOf(nodesById.values());
		String mermaid = renderMermaid(nodeList, edges);
		return new DmnLspWorkspace.DrgGraph(root.uri(), model.name(), model.namespace(), stale, mermaid, nodeList,
				List.copyOf(edges));
	}

	private static String ensureRefNode(DslModel.DslRef ref, String expectedRole, ResolvedModel root,
			Map<String, ResolvedModel> importsByAlias, Map<String, DmnLspWorkspace.DrgNode> nodesById) {
		if (ref.importAlias().isPresent()) {
			String alias = ref.importAlias().get();
			String name = ref.name();
			String id = "import:" + alias + ":" + name;
			if (!nodesById.containsKey(id)) {
				ResolvedModel imported = importsByAlias.get(alias);
				String kind = "bkm".equals(expectedRole) ? "imported_bkm" : "imported_decision";
				String typeRef = "";
				String targetUri = root.uri();
				SourceSpan.LspRange targetRange = root.lineIndex().toLspRange(ref.span());
				if (imported != null) {
					for (DslModel.DslBkm b : imported.model().bkms()) {
						if (b.name().equals(name)) {
							kind = "imported_bkm";
							typeRef = b.returnType();
							targetUri = imported.uri();
							targetRange = imported.lineIndex().toLspRange(b.span());
							break;
						}
					}
					for (DslModel.DslDecision d : imported.model().decisions()) {
						if (d.name().equals(name)) {
							kind = "imported_decision";
							typeRef = d.typeRef();
							targetUri = imported.uri();
							targetRange = imported.lineIndex().toLspRange(d.span());
							break;
						}
					}
					for (DslModel.DslInput in : imported.model().inputs()) {
						if (in.name().equals(name)) {
							kind = "imported_input";
							typeRef = in.typeRef();
							targetUri = imported.uri();
							targetRange = imported.lineIndex().toLspRange(in.span());
							break;
						}
					}
				}
				nodesById.put(id, new DmnLspWorkspace.DrgNode(id, alias + "." + name, kind, typeRef, alias, targetUri,
						targetRange));
			}
			return id;
		}
		if ("bkm".equals(expectedRole)) {
			String bkmId = "bkm:" + ref.name();
			if (nodesById.containsKey(bkmId)) {
				return bkmId;
			}
		}
		String inputId = "input:" + ref.name();
		if (nodesById.containsKey(inputId)) {
			return inputId;
		}
		String decId = "decision:" + ref.name();
		if (nodesById.containsKey(decId)) {
			return decId;
		}
		// Unresolved local placeholder
		String fallbackId = "unresolved:" + ref.name();
		nodesById.putIfAbsent(fallbackId, new DmnLspWorkspace.DrgNode(fallbackId, ref.name(), "input", "", null,
				root.uri(), root.lineIndex().toLspRange(ref.span())));
		return fallbackId;
	}

	private static void addEdge(List<DmnLspWorkspace.DrgEdge> edges, Set<String> edgeKeys, String from, String to,
			String kind) {
		String key = from + "->" + to + ":" + kind;
		if (edgeKeys.add(key)) {
			edges.add(new DmnLspWorkspace.DrgEdge(from, to, kind));
		}
	}

	private static String renderMermaid(List<DmnLspWorkspace.DrgNode> nodes, List<DmnLspWorkspace.DrgEdge> edges) {
		StringBuilder sb = new StringBuilder();
		sb.append("flowchart BT\n");
		Map<String, String> mermaidIds = new LinkedHashMap<>();
		for (int i = 0; i < nodes.size(); i++) {
			DmnLspWorkspace.DrgNode n = nodes.get(i);
			String mid = "N" + i;
			mermaidIds.put(n.id(), mid);
			String label = escapeMermaid(
					n.name() + (n.typeRef() != null && !n.typeRef().isEmpty() ? " : " + n.typeRef() : ""));
			String decl = switch (n.kind()) {
				case "input", "imported_input" -> mid + "([\"" + label + "\"])";
				case "bkm", "imported_bkm" -> mid + "[[\"" + label + "\"]]";
				default -> mid + "[\"" + label + "\"]";
			};
			sb.append("  ").append(decl).append('\n');
		}
		for (DmnLspWorkspace.DrgEdge e : edges) {
			String from = mermaidIds.get(e.from());
			String to = mermaidIds.get(e.to());
			if (from != null && to != null) {
				String arrow = "knowledge".equals(e.kind()) ? " -.-> " : " --> ";
				sb.append("  ").append(from).append(arrow).append(to).append('\n');
			}
		}
		sb.append("  classDef input fill:#e3f2fd,stroke:#1565c0,color:#0d47a1\n");
		sb.append("  classDef decision fill:#e8f5e9,stroke:#2e7d32,color:#1b5e20\n");
		sb.append("  classDef bkm fill:#fff3e0,stroke:#ef6c00,color:#e65100\n");
		sb.append("  classDef imported fill:#f3e5f5,stroke:#6a1b9a,color:#4a148c\n");
		for (DmnLspWorkspace.DrgNode n : nodes) {
			String mid = mermaidIds.get(n.id());
			String cls = switch (n.kind()) {
				case "input" -> "input";
				case "decision" -> "decision";
				case "bkm" -> "bkm";
				default -> "imported";
			};
			sb.append("  class ").append(mid).append(' ').append(cls).append('\n');
		}
		return sb.toString();
	}

	private static String escapeMermaid(String text) {
		return text.replace("\"", "'").replace("<", "&lt;").replace(">", "&gt;");
	}

	private static Optional<String> describeUnqualified(ResolvedModel root, Map<String, ResolvedModel> importsByAlias,
			String name, int line0) {
		DslModel model = root.model();
		int line1 = line0 + 1;

		// 1. Local BKM parameter (when cursor is inside that BKM)
		for (DslModel.DslBkm bkm : model.bkms()) {
			if (line1 >= bkm.span().startLine() && line1 <= bkm.span().endLine()) {
				for (DslModel.DslParam p : bkm.parameters()) {
					if (p.name().equals(name)) {
						return Optional.of("```decision\n(parameter) " + p.name() + ": " + p.typeRef()
								+ "\n```\nParameter of BKM `" + bkm.name() + "`.");
					}
				}
			}
		}

		// 2. Local record field declaration (when cursor is inside a `type ... { ...
		// }`)
		for (DslModel.DslType t : model.types()) {
			if (t.kind() == DslModel.TypeKind.RECORD && line1 >= t.span().startLine() && line1 <= t.span().endLine()) {
				for (DslModel.DslRecordField f : t.fields()) {
					if (f.name().equals(name) && f.span().startLine() == line1) {
						return Optional.of(formatFieldHover(t.name(), f, null));
					}
				}
			}
		}

		// 3. Local input
		for (DslModel.DslInput in : model.inputs()) {
			if (in.name().equals(name)) {
				StringBuilder sb = new StringBuilder();
				sb.append("```decision\ninput ").append(in.name()).append(": ").append(in.typeRef()).append("\n```");
				findType(root, importsByAlias, in.typeRef()).ifPresent(t -> appendTypeSummary(sb, t));
				return Optional.of(sb.toString());
			}
		}

		// 4. Local decision
		for (DslModel.DslDecision dec : model.decisions()) {
			if (dec.name().equals(name)) {
				StringBuilder sb = new StringBuilder();
				sb.append("```decision\ndecision ").append(dec.name()).append(": ").append(dec.typeRef())
						.append("\n```");
				if (!dec.requires().isEmpty()) {
					sb.append("\n\n**Requires:** ").append(dec.requires().stream().map(DmnLspSymbolIndex::formatRef)
							.collect(Collectors.joining(", ")));
				}
				if (!dec.uses().isEmpty()) {
					sb.append("\n\n**Uses:** ").append(
							dec.uses().stream().map(DmnLspSymbolIndex::formatRef).collect(Collectors.joining(", ")));
				}
				dec.table().ifPresent(tbl -> sb.append("\n\n**Decision table:** hit policy `").append(tbl.hitPolicy())
						.append("` (").append(tbl.rules().size()).append(" rule(s))"));
				findType(root, importsByAlias, dec.typeRef()).ifPresent(t -> appendTypeSummary(sb, t));
				return Optional.of(sb.toString());
			}
		}

		// 5. Local BKM
		for (DslModel.DslBkm bkm : model.bkms()) {
			if (bkm.name().equals(name)) {
				return Optional.of(formatBkmHover(bkm, null, null));
			}
		}

		// 6. Local type
		for (DslModel.DslType t : model.types()) {
			if (t.name().equals(name)) {
				return Optional.of(formatTypeHover(t, null));
			}
		}

		// 7. Import alias
		for (DslModel.DslImport imp : model.imports()) {
			if (imp.alias().equals(name)) {
				StringBuilder sb = new StringBuilder();
				sb.append("```decision\nimport ").append(imp.alias()).append(" from \"").append(imp.locationUri())
						.append("\" namespace \"").append(imp.namespace()).append("\"\n```");
				ResolvedModel imported = importsByAlias.get(imp.alias());
				if (imported != null) {
					DslModel im = imported.model();
					sb.append("\n\nModel `").append(im.name()).append("` — ").append(im.bkms().size())
							.append(" BKM(s), ").append(im.decisions().size()).append(" decision(s), ")
							.append(im.types().size()).append(" type(s).");
				}
				return Optional.of(sb.toString());
			}
		}

		// 8. Built-in FEEL type
		String builtinDoc = BUILTIN_TYPE_DOCS.get(name);
		if (builtinDoc != null) {
			return Optional.of("```decision\n(type) " + name + "\n```\n" + builtinDoc);
		}

		return Optional.empty();
	}

	private static Optional<String> describeImportedMember(String alias, ResolvedModel imported, String memberName) {
		DslModel im = imported.model();
		for (DslModel.DslBkm bkm : im.bkms()) {
			if (bkm.name().equals(memberName)) {
				return Optional.of(formatBkmHover(bkm, alias, im.name()));
			}
		}
		for (DslModel.DslDecision dec : im.decisions()) {
			if (dec.name().equals(memberName)) {
				return Optional.of("```decision\ndecision " + alias + "." + dec.name() + ": " + dec.typeRef()
						+ "\n```\nImported from `" + im.name() + "`.");
			}
		}
		for (DslModel.DslInput in : im.inputs()) {
			if (in.name().equals(memberName)) {
				return Optional.of("```decision\ninput " + alias + "." + in.name() + ": " + in.typeRef()
						+ "\n```\nImported from `" + im.name() + "`.");
			}
		}
		for (DslModel.DslType t : im.types()) {
			if (t.name().equals(memberName)) {
				return Optional.of(formatTypeHover(t, alias + " (" + im.name() + ")"));
			}
		}
		return Optional.empty();
	}

	private static Optional<String> describeRecordFieldAccess(ResolvedModel root,
			Map<String, ResolvedModel> importsByAlias, String ownerName, String fieldName, int line0) {
		String typeRef = resolveOwnerTypeRef(root.model(), ownerName, line0);
		if (typeRef == null) {
			return Optional.empty();
		}
		Optional<DslModel.DslType> typeOpt = findType(root, importsByAlias, typeRef);
		if (typeOpt.isEmpty() || typeOpt.get().kind() != DslModel.TypeKind.RECORD) {
			return Optional.empty();
		}
		DslModel.DslType type = typeOpt.get();
		for (DslModel.DslRecordField f : type.fields()) {
			if (f.name().equals(fieldName)) {
				return Optional.of(formatFieldHover(type.name(), f, ownerName));
			}
		}
		return Optional.empty();
	}

	private static Optional<DmnLspWorkspace.LspLocation> locateUnqualified(ResolvedModel root,
			Map<String, ResolvedModel> importsByAlias, String name, int line0) {
		DslModel model = root.model();
		int line1 = line0 + 1;

		// 1. BKM parameter in enclosing BKM
		for (DslModel.DslBkm bkm : model.bkms()) {
			if (line1 >= bkm.span().startLine() && line1 <= bkm.span().endLine()) {
				for (DslModel.DslParam p : bkm.parameters()) {
					if (p.name().equals(name)) {
						return Optional
								.of(new DmnLspWorkspace.LspLocation(root.uri(), root.lineIndex().toLspRange(p.span())));
					}
				}
			}
		}

		// 2. Local declarations
		Optional<DmnLspWorkspace.LspLocation> local = locateMemberInModel(root, name);
		if (local.isPresent()) {
			return local;
		}

		// 3. Import alias -> jump to imported file's model declaration (or local import
		// line if unresolved)
		for (DslModel.DslImport imp : model.imports()) {
			if (imp.alias().equals(name)) {
				ResolvedModel target = importsByAlias.get(imp.alias());
				if (target != null) {
					return Optional.of(new DmnLspWorkspace.LspLocation(target.uri(),
							target.lineIndex().toLspRange(target.model().modelDeclSpan())));
				}
				return Optional
						.of(new DmnLspWorkspace.LspLocation(root.uri(), root.lineIndex().toLspRange(imp.span())));
			}
		}

		return Optional.empty();
	}

	private static Optional<DmnLspWorkspace.LspLocation> locateMemberInModel(ResolvedModel rm, String name) {
		DslModel m = rm.model();
		for (DslModel.DslInput in : m.inputs()) {
			if (in.name().equals(name)) {
				return Optional.of(new DmnLspWorkspace.LspLocation(rm.uri(), rm.lineIndex().toLspRange(in.span())));
			}
		}
		for (DslModel.DslDecision dec : m.decisions()) {
			if (dec.name().equals(name)) {
				return Optional.of(new DmnLspWorkspace.LspLocation(rm.uri(), rm.lineIndex().toLspRange(dec.span())));
			}
		}
		for (DslModel.DslBkm bkm : m.bkms()) {
			if (bkm.name().equals(name)) {
				return Optional.of(new DmnLspWorkspace.LspLocation(rm.uri(), rm.lineIndex().toLspRange(bkm.span())));
			}
		}
		for (DslModel.DslType t : m.types()) {
			if (t.name().equals(name)) {
				return Optional.of(new DmnLspWorkspace.LspLocation(rm.uri(), rm.lineIndex().toLspRange(t.span())));
			}
		}
		return Optional.empty();
	}

	private static Optional<DmnLspWorkspace.LspLocation> locateRecordFieldAccess(ResolvedModel root,
			Map<String, ResolvedModel> importsByAlias, String ownerName, String fieldName, int line0) {
		String typeRef = resolveOwnerTypeRef(root.model(), ownerName, line0);
		if (typeRef == null) {
			return Optional.empty();
		}
		// Check local types first
		for (DslModel.DslType t : root.model().types()) {
			if (t.name().equals(typeRef) && t.kind() == DslModel.TypeKind.RECORD) {
				for (DslModel.DslRecordField f : t.fields()) {
					if (f.name().equals(fieldName)) {
						return Optional
								.of(new DmnLspWorkspace.LspLocation(root.uri(), root.lineIndex().toLspRange(f.span())));
					}
				}
			}
		}
		// Check imported types (both `Alias.TypeName` and unqualified `TypeName`)
		int dot = typeRef.indexOf('.');
		if (dot > 0) {
			ResolvedModel imp = importsByAlias.get(typeRef.substring(0, dot));
			String simple = typeRef.substring(dot + 1);
			if (imp != null) {
				for (DslModel.DslType t : imp.model().types()) {
					if (t.name().equals(simple) && t.kind() == DslModel.TypeKind.RECORD) {
						for (DslModel.DslRecordField f : t.fields()) {
							if (f.name().equals(fieldName)) {
								return Optional.of(new DmnLspWorkspace.LspLocation(imp.uri(),
										imp.lineIndex().toLspRange(f.span())));
							}
						}
					}
				}
			}
		}
		return Optional.empty();
	}

	private static String resolveOwnerTypeRef(DslModel model, String ownerName, int line0) {
		int line1 = line0 + 1;
		for (DslModel.DslBkm bkm : model.bkms()) {
			if (line1 >= bkm.span().startLine() && line1 <= bkm.span().endLine()) {
				for (DslModel.DslParam p : bkm.parameters()) {
					if (p.name().equals(ownerName)) {
						return p.typeRef();
					}
				}
			}
		}
		for (DslModel.DslInput in : model.inputs()) {
			if (in.name().equals(ownerName)) {
				return in.typeRef();
			}
		}
		for (DslModel.DslDecision dec : model.decisions()) {
			if (dec.name().equals(ownerName)) {
				return dec.typeRef();
			}
		}
		return null;
	}

	private static Optional<DslModel.DslType> findType(ResolvedModel root, Map<String, ResolvedModel> importsByAlias,
			String typeRef) {
		if (typeRef == null || typeRef.isBlank()) {
			return Optional.empty();
		}
		for (DslModel.DslType t : root.model().types()) {
			if (t.name().equals(typeRef)) {
				return Optional.of(t);
			}
		}
		int dot = typeRef.indexOf('.');
		if (dot > 0) {
			ResolvedModel imp = importsByAlias.get(typeRef.substring(0, dot));
			String simple = typeRef.substring(dot + 1);
			if (imp != null) {
				for (DslModel.DslType t : imp.model().types()) {
					if (t.name().equals(simple)) {
						return Optional.of(t);
					}
				}
			}
		}
		return Optional.empty();
	}

	private static String formatBkmHover(DslModel.DslBkm bkm, String importAlias, String importModelName) {
		String params = bkm.parameters().stream().map(p -> p.name() + ": " + p.typeRef())
				.collect(Collectors.joining(", "));
		String prefix = importAlias != null ? importAlias + "." : "";
		StringBuilder sb = new StringBuilder();
		sb.append("```decision\nbkm ").append(prefix).append(bkm.name()).append('(').append(params).append("): ")
				.append(bkm.returnType()).append("\n```");
		if (importAlias != null && importModelName != null) {
			sb.append("\n\nImported from `").append(importModelName).append("` (alias `").append(importAlias)
					.append("`).");
		}
		if (!bkm.uses().isEmpty()) {
			sb.append("\n\n**Uses:** ")
					.append(bkm.uses().stream().map(DmnLspSymbolIndex::formatRef).collect(Collectors.joining(", ")));
		}
		return sb.toString();
	}

	private static String formatTypeHover(DslModel.DslType t, String origin) {
		StringBuilder sb = new StringBuilder();
		sb.append("```decision\n");
		switch (t.kind()) {
			case RECORD -> {
				sb.append("type ").append(t.name()).append(" {\n");
				for (DslModel.DslRecordField f : t.fields()) {
					sb.append("  ").append(f.name()).append(": ").append(f.typeRef());
					f.constraint().ifPresent(c -> sb.append(" constraint ").append(c));
					sb.append('\n');
				}
				sb.append('}');
			}
			case COLLECTION -> {
				sb.append("type ").append(t.name()).append(" list<").append(t.elementOrBaseType().orElse("Any"))
						.append('>');
				t.constraint().ifPresent(c -> sb.append(" constraint ").append(c));
			}
			case ALIAS -> {
				sb.append("type ").append(t.name()).append(" = ").append(t.elementOrBaseType().orElse("Any"));
				t.constraint().ifPresent(c -> sb.append(" constraint ").append(c));
			}
		}
		sb.append("\n```");
		t.constraint().ifPresent(c -> sb.append("\n\n**Constraint:** `").append(c).append('`'));
		if (origin != null) {
			sb.append("\n\nImported from `").append(origin).append("`.");
		}
		return sb.toString();
	}

	private static String formatFieldHover(String typeName, DslModel.DslRecordField field, String ownerName) {
		StringBuilder sb = new StringBuilder();
		sb.append("```decision\n(field) ").append(typeName).append('.').append(field.name()).append(": ")
				.append(field.typeRef()).append("\n```");
		field.constraint().ifPresent(c -> sb.append("\n\n**Constraint:** `").append(c).append('`'));
		if (ownerName != null) {
			sb.append("\n\nField of record type `").append(typeName).append("` accessed via `").append(ownerName)
					.append("`.");
		}
		return sb.toString();
	}

	private static void appendTypeSummary(StringBuilder sb, DslModel.DslType t) {
		if (t.kind() == DslModel.TypeKind.RECORD && !t.fields().isEmpty()) {
			sb.append("\n\n**Fields (`").append(t.name()).append("`):** ");
			sb.append(t.fields().stream().map(f -> "`" + f.name() + ": " + f.typeRef() + "`")
					.collect(Collectors.joining(", ")));
		} else if (t.constraint().isPresent()) {
			sb.append("\n\n**Constraint (`").append(t.name()).append("`):** `").append(t.constraint().get())
					.append('`');
		}
	}

	private static String formatRef(DslModel.DslRef ref) {
		return ref.importAlias().map(a -> "`" + a + "." + ref.name() + "`").orElse("`" + ref.name() + "`");
	}

	private static CursorToken extractCursorToken(String line, int utf16Char0) {
		int len = line.length();
		if (len == 0) {
			return null;
		}
		int col = Math.max(0, Math.min(utf16Char0, len));

		// Check if cursor is inside a double-quoted string literal (for import
		// location navigation)
		String quoted = extractQuotedStringAt(line, col);

		// Adjust col left by 1 if cursor is right after an identifier char
		int probe = col;
		if (probe == len || !isIdentChar(line.charAt(probe))) {
			if (probe > 0 && isIdentChar(line.charAt(probe - 1))) {
				probe--;
			} else if (quoted != null) {
				return new CursorToken("", col, col, null, null, false, quoted);
			} else {
				return null;
			}
		}

		int start = probe;
		while (start > 0 && isIdentChar(line.charAt(start - 1))) {
			start--;
		}
		int end = probe + 1;
		while (end < len && isIdentChar(line.charAt(end))) {
			end++;
		}
		String token = line.substring(start, end);

		// Check for preceding `Qualifier.`
		if (start >= 2 && line.charAt(start - 1) == '.' && isIdentChar(line.charAt(start - 2))) {
			int qStart = start - 2;
			while (qStart > 0 && isIdentChar(line.charAt(qStart - 1))) {
				qStart--;
			}
			String qualifier = line.substring(qStart, start - 1);
			return new CursorToken(token, start, end, qualifier, token, false, quoted);
		}

		// Check for following `.Member`
		if (end + 1 < len && line.charAt(end) == '.' && isIdentChar(line.charAt(end + 1))) {
			int mEnd = end + 2;
			while (mEnd < len && isIdentChar(line.charAt(mEnd))) {
				mEnd++;
			}
			String member = line.substring(end + 1, mEnd);
			return new CursorToken(token, start, end, token, member, true, quoted);
		}

		return new CursorToken(token, start, end, null, null, false, quoted);
	}

	private static String extractQuotedStringAt(String line, int col) {
		boolean inQuote = false;
		int quoteStart = -1;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (c == '"' && (i == 0 || line.charAt(i - 1) != '\\')) {
				if (!inQuote) {
					inQuote = true;
					quoteStart = i;
				} else {
					if (col >= quoteStart && col <= i) {
						return line.substring(quoteStart + 1, i);
					}
					inQuote = false;
					quoteStart = -1;
				}
			}
		}
		return null;
	}

	private static boolean isIdentChar(char c) {
		return Character.isLetterOrDigit(c) || c == '_';
	}

	static String extractLine(String text, int line0) {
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
}
