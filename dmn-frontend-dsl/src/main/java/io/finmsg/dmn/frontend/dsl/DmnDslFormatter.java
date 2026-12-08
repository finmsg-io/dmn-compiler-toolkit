package io.finmsg.dmn.frontend.dsl;

import io.finmsg.dmn.frontend.dsl.DslModel.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Deterministic, comment-preserving, strictly idempotent canonical formatter
 * for {@code .decision} DSL models ({@code format(format(x)) == format(x)} with
 * zero comment loss across headers, imports, types, inputs, BKMs, expressions,
 * decision tables, inline tests, and EOF).
 */
public final class DmnDslFormatter {

	private static final Pattern SIMPLE_IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

	private DmnDslFormatter() {
	}

	public static String format(DslModel model) {
		CommentAttachments attachments = CommentAttachments.attach(model);
		StringBuilder sb = new StringBuilder();

		// Headers: model, namespace, optional id
		emitLeading(sb, attachments.leading(model.modelDeclSpan()), "");
		sb.append("model ").append(formatName(model.name()));
		emitTrailing(sb, attachments.trailing(model.modelDeclSpan()));

		emitLeading(sb, attachments.leading(model.namespaceDeclSpan()), "");
		sb.append("namespace ").append(quote(model.namespace()));
		emitTrailing(sb, attachments.trailing(model.namespaceDeclSpan()));

		if (model.id().isPresent()) {
			SourceSpan idSpan = model.idDeclSpan().orElse(SourceSpan.point(1, 1));
			emitLeading(sb, attachments.leading(idSpan), "");
			sb.append("id ").append(quote(model.id().get()));
			emitTrailing(sb, attachments.trailing(idSpan));
		}

		if (!model.imports().isEmpty()) {
			sb.append('\n');
			for (DslImport imp : model.imports()) {
				emitLeading(sb, attachments.leading(imp.span()), "");
				sb.append("import ").append(formatName(imp.alias())).append(" from ").append(quote(imp.locationUri()))
						.append(" namespace ").append(quote(imp.namespace()));
				emitTrailing(sb, attachments.trailing(imp.span()));
			}
		}

		for (DslType type : model.types()) {
			sb.append('\n');
			emitLeading(sb, attachments.leading(type.span()), "");
			sb.append("type ").append(formatName(type.name()));
			type.id().ifPresent(id -> sb.append(" id ").append(quote(id)));
			switch (type.kind()) {
				case RECORD -> {
					sb.append(" {");
					emitTrailing(sb, attachments.headerTrailing(type.span()));
					for (DslRecordField field : type.fields()) {
						emitLeading(sb, attachments.leading(field.span()), "  ");
						sb.append("  ").append(formatName(field.name())).append(": ").append(field.typeRef());
						field.constraint().ifPresent(c -> sb.append(" constraint ").append(c));
						emitTrailing(sb, attachments.trailing(field.span()));
					}
					emitLeading(sb, attachments.blockEnd(type.span()), "  ");
					sb.append("}");
					emitTrailing(sb, attachments.trailing(type.span()));
				}
				case COLLECTION -> {
					sb.append(" list<").append(type.elementOrBaseType().orElseThrow()).append('>');
					emitTrailing(sb, attachments.trailing(type.span()));
				}
				case ALIAS -> {
					sb.append(" = ").append(type.elementOrBaseType().orElseThrow());
					type.constraint().ifPresent(c -> sb.append(" constraint ").append(c));
					emitTrailing(sb, attachments.trailing(type.span()));
				}
			}
		}

		if (!model.inputs().isEmpty()) {
			sb.append('\n');
			for (DslInput input : model.inputs()) {
				emitLeading(sb, attachments.leading(input.span()), "");
				sb.append("input ").append(formatName(input.name()));
				input.id().ifPresent(id -> sb.append(" id ").append(quote(id)));
				sb.append(": ").append(input.typeRef());
				emitTrailing(sb, attachments.trailing(input.span()));
			}
		}

		for (DslBkm bkm : model.bkms()) {
			sb.append('\n');
			emitLeading(sb, attachments.leading(bkm.span()), "");
			sb.append("bkm ").append(formatName(bkm.name()));
			bkm.id().ifPresent(id -> sb.append(" id ").append(quote(id)));
			sb.append('(');
			sb.append(bkm.parameters().stream().map(p -> formatName(p.name()) + ": " + p.typeRef())
					.collect(Collectors.joining(", ")));
			sb.append("): ").append(bkm.returnType());
			emitTrailing(sb, attachments.headerTrailing(bkm.span()));
			if (!bkm.uses().isEmpty()) {
				sb.append("  uses ").append(formatRefs(bkm.uses())).append('\n');
			}
			emitLeading(sb, attachments.blockEnd(bkm.span()), "  ");
			sb.append("  = ").append(bkm.bodyFeel());
			emitTrailing(sb, attachments.trailing(bkm.span()));
		}

		for (DslDecision dec : model.decisions()) {
			sb.append('\n');
			emitLeading(sb, attachments.leading(dec.span()), "");
			sb.append("decision ").append(formatName(dec.name()));
			dec.id().ifPresent(id -> sb.append(" id ").append(quote(id)));
			sb.append(": ").append(dec.typeRef());
			emitTrailing(sb, attachments.headerTrailing(dec.span()));
			if (!dec.requires().isEmpty()) {
				sb.append("  requires ").append(formatRefs(dec.requires())).append('\n');
			}
			if (!dec.uses().isEmpty()) {
				sb.append("  uses ").append(formatRefs(dec.uses())).append('\n');
			}
			if (dec.table().isPresent()) {
				DslTable table = dec.table().get();
				emitLeading(sb, attachments.leading(table.span()), "  ");
				sb.append("  table ").append(table.hitPolicy()).append(" {");
				emitTrailing(sb, attachments.headerTrailing(table.span()));
				emitLeading(sb, attachments.tableHeaderLeading(table.span()), "    ");
				sb.append("    when ");
				sb.append(table.inputs().stream()
						.map(in -> in.expressionFeel() + in.typeRef().map(t -> ": " + t).orElse(""))
						.collect(Collectors.joining(" | ")));
				sb.append(" => ");
				sb.append(table.outputs().stream()
						.map(out -> out.name().map(n -> formatName(n) + ": ").orElse("") + out.typeRef().orElse("")
								+ out.defaultFeel().map(d -> " default " + d).orElse(""))
						.collect(Collectors.joining(" | ")));
				emitTrailing(sb, attachments.tableHeaderTrailing(table.span()));
				for (DslTableRule rule : table.rules()) {
					emitLeading(sb, attachments.leading(rule.span()), "    ");
					sb.append("    | ").append(String.join(" | ", rule.inputEntries())).append(" | => ")
							.append(String.join(" | ", rule.outputEntries()));
					emitTrailing(sb, attachments.trailing(rule.span()));
				}
				emitLeading(sb, attachments.blockEnd(table.span()), "    ");
				sb.append("  }");
				emitTrailing(sb, attachments.trailing(table.span()));
			} else {
				emitLeading(sb, attachments.blockEnd(dec.span()), "  ");
				sb.append("  = ").append(dec.literalFeel().orElseThrow());
				emitTrailing(sb, attachments.trailing(dec.span()));
			}
		}

		for (DslTest test : model.tests()) {
			sb.append('\n');
			emitLeading(sb, attachments.leading(test.span()), "");
			sb.append("test ").append(quote(test.name())).append(" {");
			emitTrailing(sb, attachments.headerTrailing(test.span()));
			for (DslTestEntry given : test.givens()) {
				emitLeading(sb, attachments.leading(given.span()), "  ");
				sb.append("  given ").append(formatName(given.name())).append(" = ").append(given.feelExpression());
				emitTrailing(sb, attachments.trailing(given.span()));
			}
			for (DslTestEntry expect : test.expects()) {
				emitLeading(sb, attachments.leading(expect.span()), "  ");
				sb.append("  expect ").append(formatName(expect.name())).append(" = ").append(expect.feelExpression());
				emitTrailing(sb, attachments.trailing(expect.span()));
			}
			emitLeading(sb, attachments.blockEnd(test.span()), "  ");
			sb.append("}");
			emitTrailing(sb, attachments.trailing(test.span()));
		}

		if (!attachments.eof().isEmpty()) {
			sb.append('\n');
			emitLeading(sb, attachments.eof(), "");
		}

		return sb.toString();
	}

	private static void emitLeading(StringBuilder sb, List<DslComment> comments, String indent) {
		for (DslComment c : comments) {
			sb.append(indent).append(c.text().trim()).append('\n');
		}
	}

	private static void emitTrailing(StringBuilder sb, List<DslComment> comments) {
		for (DslComment c : comments) {
			sb.append(' ').append(c.text().trim());
		}
		sb.append('\n');
	}

	private static String formatRefs(List<DslRef> refs) {
		return refs.stream().map(ref -> {
			String base = ref.importAlias().map(a -> a + "." + formatName(ref.name()))
					.orElseGet(() -> formatName(ref.name()));
			return ref.explicitElementId().map(id -> base + "#" + id).orElse(base);
		}).collect(Collectors.joining(", "));
	}

	private static String formatName(String name) {
		if (SIMPLE_IDENT.matcher(name).matches()) {
			return name;
		}
		return quote(name);
	}

	private static String quote(String value) {
		String escaped = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
				.replace("\t", "\\t");
		return "\"" + escaped + "\"";
	}

	/**
	 * Pre-pass that deterministically assigns every {@link DslComment} in a
	 * {@link DslModel} to an exact structural slot (leading, trailing, block-end,
	 * or EOF), guaranteeing zero comment loss and strict idempotence even when
	 * top-level sections are canonically reordered.
	 */
	private static final class CommentAttachments {
		private final Map<SourceSpan, List<DslComment>> leading = new IdentityHashMap<>();
		private final Map<SourceSpan, List<DslComment>> trailing = new IdentityHashMap<>();
		private final Map<SourceSpan, List<DslComment>> headerTrailing = new IdentityHashMap<>();
		private final Map<SourceSpan, List<DslComment>> blockEnd = new IdentityHashMap<>();
		private final Map<SourceSpan, List<DslComment>> tableHeaderLeading = new IdentityHashMap<>();
		private final Map<SourceSpan, List<DslComment>> tableHeaderTrailing = new IdentityHashMap<>();
		private final List<DslComment> eof = new ArrayList<>();

		List<DslComment> leading(SourceSpan span) {
			return leading.getOrDefault(span, List.of());
		}

		List<DslComment> trailing(SourceSpan span) {
			return trailing.getOrDefault(span, List.of());
		}

		List<DslComment> headerTrailing(SourceSpan span) {
			return headerTrailing.getOrDefault(span, List.of());
		}

		List<DslComment> blockEnd(SourceSpan span) {
			return blockEnd.getOrDefault(span, List.of());
		}

		List<DslComment> tableHeaderLeading(SourceSpan span) {
			return tableHeaderLeading.getOrDefault(span, List.of());
		}

		List<DslComment> tableHeaderTrailing(SourceSpan span) {
			return tableHeaderTrailing.getOrDefault(span, List.of());
		}

		List<DslComment> eof() {
			return eof;
		}

		static CommentAttachments attach(DslModel model) {
			CommentAttachments out = new CommentAttachments();
			if (model.comments().isEmpty()) {
				return out;
			}

			// Collect inline FEEL spans whose raw text already embeds any /* ... */ inside
			// them
			List<SourceSpan> embeddedFeelSpans = new ArrayList<>();
			for (DslType t : model.types()) {
				t.constraintSourceMap().ifPresent(m -> embeddedFeelSpans.add(m.hostSpan()));
				for (DslRecordField f : t.fields()) {
					f.constraintSourceMap().ifPresent(m -> embeddedFeelSpans.add(m.hostSpan()));
				}
			}
			for (DslBkm b : model.bkms()) {
				b.bodySourceMap().ifPresent(m -> embeddedFeelSpans.add(m.hostSpan()));
			}
			for (DslDecision d : model.decisions()) {
				d.literalSourceMap().ifPresent(m -> embeddedFeelSpans.add(m.hostSpan()));
				d.table().ifPresent(tbl -> {
					for (DslTableInput in : tbl.inputs()) {
						in.expressionSourceMap().ifPresent(m -> embeddedFeelSpans.add(m.hostSpan()));
					}
					for (DslTableOutput o : tbl.outputs()) {
						o.defaultSourceMap().ifPresent(m -> embeddedFeelSpans.add(m.hostSpan()));
					}
					for (DslTableRule r : tbl.rules()) {
						r.inputSourceMaps().forEach(m -> embeddedFeelSpans.add(m.hostSpan()));
						r.outputSourceMaps().forEach(m -> embeddedFeelSpans.add(m.hostSpan()));
					}
				});
			}
			for (DslTest test : model.tests()) {
				for (DslTestEntry g : test.givens()) {
					g.expressionSourceMap().ifPresent(m -> embeddedFeelSpans.add(m.hostSpan()));
				}
				for (DslTestEntry e : test.expects()) {
					e.expressionSourceMap().ifPresent(m -> embeddedFeelSpans.add(m.hostSpan()));
				}
			}

			// Build sorted list of top-level anchors by startOffset
			List<SourceSpan> topLevel = new ArrayList<>();
			topLevel.add(model.modelDeclSpan());
			topLevel.add(model.namespaceDeclSpan());
			model.idDeclSpan().ifPresent(topLevel::add);
			model.imports().forEach(i -> topLevel.add(i.span()));
			model.types().forEach(t -> topLevel.add(t.span()));
			model.inputs().forEach(i -> topLevel.add(i.span()));
			model.bkms().forEach(b -> topLevel.add(b.span()));
			model.decisions().forEach(d -> topLevel.add(d.span()));
			model.tests().forEach(t -> topLevel.add(t.span()));
			topLevel.sort(Comparator.comparingInt(SourceSpan::startOffset));

			for (DslComment comment : model.comments()) {
				if (isStrictlyInside(comment.span(), embeddedFeelSpans)) {
					continue;
				}
				if (attachInsideContainer(out, model, comment)) {
					continue;
				}
				attachTopLevel(out, topLevel, comment);
			}
			return out;
		}

		private static boolean isStrictlyInside(SourceSpan c, List<SourceSpan> hosts) {
			for (SourceSpan h : hosts) {
				if (c.startOffset() >= h.startOffset() && c.endOffset() <= h.endOffset()) {
					return true;
				}
			}
			return false;
		}

		private static boolean attachInsideContainer(CommentAttachments out, DslModel model, DslComment c) {
			int off = c.span().startOffset();
			int line = c.span().startLine();

			for (DslType t : model.types()) {
				if (t.kind() == TypeKind.RECORD && contains(t.span(), off)) {
					if (line == t.span().startLine()) {
						add(out.headerTrailing, t.span(), c);
						return true;
					}
					List<SourceSpan> members = t.fields().stream().map(DslRecordField::span).toList();
					attachInBlock(out, t.span(), members, c);
					return true;
				}
			}

			for (DslBkm b : model.bkms()) {
				if (contains(b.span(), off)) {
					if (line == b.span().startLine()) {
						add(out.headerTrailing, b.span(), c);
					} else {
						add(out.blockEnd, b.span(), c);
					}
					return true;
				}
			}

			for (DslDecision d : model.decisions()) {
				if (contains(d.span(), off)) {
					if (line == d.span().startLine()) {
						add(out.headerTrailing, d.span(), c);
						return true;
					}
					if (d.table().isPresent()) {
						DslTable tbl = d.table().get();
						if (off < tbl.span().startOffset()) {
							add(out.leading, tbl.span(), c);
							return true;
						}
						if (contains(tbl.span(), off)) {
							if (line == tbl.span().startLine()) {
								add(out.headerTrailing, tbl.span(), c);
								return true;
							}
							int whenLine = tbl.inputs().isEmpty()
									? tbl.span().startLine() + 1
									: tbl.inputs().getFirst().span().startLine();
							int whenEndOffset = tbl.outputs().isEmpty()
									? tbl.span().startOffset()
									: tbl.outputs().getLast().span().endOffset();
							if (line < whenLine) {
								add(out.tableHeaderLeading, tbl.span(), c);
								return true;
							}
							if (line == whenLine && off >= whenEndOffset) {
								add(out.tableHeaderTrailing, tbl.span(), c);
								return true;
							}
							List<SourceSpan> rules = tbl.rules().stream().map(DslTableRule::span).toList();
							attachInBlock(out, tbl.span(), rules, c);
							return true;
						}
					}
					add(out.blockEnd, d.span(), c);
					return true;
				}
			}

			for (DslTest test : model.tests()) {
				if (contains(test.span(), off)) {
					if (line == test.span().startLine()) {
						add(out.headerTrailing, test.span(), c);
						return true;
					}
					List<SourceSpan> entries = new ArrayList<>();
					test.givens().forEach(g -> entries.add(g.span()));
					test.expects().forEach(e -> entries.add(e.span()));
					entries.sort(Comparator.comparingInt(SourceSpan::startOffset));
					attachInBlock(out, test.span(), entries, c);
					return true;
				}
			}

			return false;
		}

		private static void attachInBlock(CommentAttachments out, SourceSpan blockSpan, List<SourceSpan> members,
				DslComment c) {
			int off = c.span().startOffset();
			int line = c.span().startLine();
			for (SourceSpan m : members) {
				if (line == m.endLine() && off >= m.endOffset()) {
					add(out.trailing, m, c);
					return;
				}
			}
			for (SourceSpan m : members) {
				if (off < m.startOffset()) {
					add(out.leading, m, c);
					return;
				}
			}
			add(out.blockEnd, blockSpan, c);
		}

		private static void attachTopLevel(CommentAttachments out, List<SourceSpan> topLevel, DslComment c) {
			int off = c.span().startOffset();
			int line = c.span().startLine();
			// Check trailing same-line comment on any top-level declaration
			for (SourceSpan s : topLevel) {
				if (line == s.endLine() && off >= s.endOffset()) {
					add(out.trailing, s, c);
					return;
				}
			}
			// Otherwise attach as leading comment of the next top-level declaration
			for (SourceSpan s : topLevel) {
				if (off < s.startOffset()) {
					add(out.leading, s, c);
					return;
				}
			}
			out.eof.add(c);
		}

		private static boolean contains(SourceSpan outer, int offset) {
			return offset >= outer.startOffset() && offset < outer.endOffset();
		}

		private static void add(Map<SourceSpan, List<DslComment>> map, SourceSpan key, DslComment comment) {
			map.computeIfAbsent(key, k -> new ArrayList<>()).add(comment);
		}
	}
}
