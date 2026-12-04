package io.finmsg.dmn.frontend.dsl;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Maps offsets and line/column coordinates inside a normalized embedded FEEL
 * expression back to exact {@link SourceSpan}s in the originating
 * {@code .decision} source file, preserving accuracy across multiline
 * expressions, quoted identifiers, and non-BMP Unicode characters.
 */
public final class FeelSourceMap {

	/**
	 * A contiguous slice of normalized FEEL text {@code [normStart, normEnd)}
	 * corresponding to {@code [origStart, origEnd)} in the original
	 * {@code .decision} source string.
	 */
	public record Segment(int normStart, int normEnd, int origStart, int origEnd) {
	}

	private final String normalizedFeel;
	private final SourceSpan hostSpan;
	private final List<Segment> segments;
	private final SourceLineIndex feelLineIndex;

	public FeelSourceMap(String normalizedFeel, SourceSpan hostSpan, List<Segment> segments) {
		this.normalizedFeel = Objects.requireNonNull(normalizedFeel, "normalizedFeel");
		this.hostSpan = Objects.requireNonNull(hostSpan, "hostSpan");
		this.segments = List.copyOf(segments);
		this.feelLineIndex = new SourceLineIndex(normalizedFeel);
	}

	public static FeelSourceMap singleSpan(String normalizedFeel, SourceSpan hostSpan) {
		List<Segment> segs = normalizedFeel.isEmpty()
				? List.of()
				: List.of(new Segment(0, normalizedFeel.length(), hostSpan.startOffset(), hostSpan.endOffset()));
		return new FeelSourceMap(normalizedFeel, hostSpan, segs);
	}

	public String normalizedFeel() {
		return normalizedFeel;
	}

	public SourceSpan hostSpan() {
		return hostSpan;
	}

	public List<Segment> segments() {
		return segments;
	}

	/**
	 * Maps a 1-based FEEL {@code line} and 0-based FEEL {@code charPositionInLine}
	 * (ANTLR convention) to a {@link SourceSpan} in the original {@code .decision}
	 * document.
	 */
	public SourceSpan mapFeelPosition(SourceLineIndex dslIndex, int feelLine, int feelCharPositionInLine) {
		Objects.requireNonNull(dslIndex, "dslIndex");
		int normOffset = feelLineIndex.offsetOf(Math.max(1, feelLine), Math.max(0, feelCharPositionInLine) + 1);
		return mapFeelOffsetRange(dslIndex, normOffset, Math.min(normalizedFeel.length(), normOffset + 1));
	}

	/**
	 * Maps a UTF-16 offset and length inside {@code normalizedFeel} to an exact
	 * {@link SourceSpan} in the original {@code .decision} document.
	 */
	public SourceSpan mapFeelOffsetRange(SourceLineIndex dslIndex, int feelOffset, int feelEndOffset) {
		Objects.requireNonNull(dslIndex, "dslIndex");
		if (segments.isEmpty()) {
			return hostSpan;
		}
		int clampedStart = Math.max(0, Math.min(feelOffset, normalizedFeel.length()));
		int clampedEnd = Math.max(clampedStart, Math.min(feelEndOffset, normalizedFeel.length()));
		int origStart = mapSingleOffset(clampedStart, true);
		int origEnd = clampedEnd > clampedStart ? mapSingleOffset(clampedEnd, false) : origStart;
		if (origEnd < origStart) {
			origEnd = origStart;
		}
		return dslIndex.spanOf(origStart, origEnd);
	}

	private int mapSingleOffset(int normOffset, boolean preferStart) {
		for (Segment seg : segments) {
			if (normOffset >= seg.normStart() && normOffset < seg.normEnd()) {
				int delta = normOffset - seg.normStart();
				return Math.min(seg.origEnd(), seg.origStart() + delta);
			}
			if (!preferStart && normOffset == seg.normEnd()) {
				return seg.origEnd();
			}
		}
		// Falls in a synthetic join space between segments or at end-of-expression
		for (int i = 0; i < segments.size(); i++) {
			Segment seg = segments.get(i);
			if (normOffset < seg.normStart()) {
				return preferStart ? seg.origStart() : (i > 0 ? segments.get(i - 1).origEnd() : seg.origStart());
			}
		}
		return segments.getLast().origEnd();
	}

	/**
	 * Builder for assembling multiline normalized FEEL expressions while tracking
	 * exact original source segments.
	 */
	public static final class Builder {
		private final StringBuilder text = new StringBuilder();
		private final List<Segment> segments = new ArrayList<>();

		public void appendSegment(String piece, int origStart, int origEnd) {
			if (piece.isEmpty()) {
				return;
			}
			if (!text.isEmpty()) {
				text.append(' ');
			}
			int normStart = text.length();
			text.append(piece);
			int normEnd = text.length();
			segments.add(new Segment(normStart, normEnd, origStart, origEnd));
		}

		public FeelSourceMap build(SourceSpan hostSpan) {
			return new FeelSourceMap(text.toString(), hostSpan, segments);
		}
	}

	/**
	 * Document-level map from lowered DMN element paths (and import indices) to
	 * their originating {@link SourceSpan}s and {@link FeelSourceMap}s in a
	 * {@code .decision} source file.
	 */
	public static final class DocumentMap {
		private final SourceLineIndex lineIndex;
		private final java.util.Map<String, FeelSourceMap> feelMaps;
		private final java.util.Map<String, SourceSpan> elementSpans;
		private final List<SourceSpan> importSpans;

		public DocumentMap(SourceLineIndex lineIndex, java.util.Map<String, FeelSourceMap> feelMaps,
				java.util.Map<String, SourceSpan> elementSpans, List<SourceSpan> importSpans) {
			this.lineIndex = Objects.requireNonNull(lineIndex, "lineIndex");
			this.feelMaps = java.util.Map.copyOf(feelMaps);
			this.elementSpans = java.util.Map.copyOf(elementSpans);
			this.importSpans = List.copyOf(importSpans);
		}

		public SourceLineIndex lineIndex() {
			return lineIndex;
		}

		public Optional<FeelSourceMap> feelMap(String path) {
			if (path == null) {
				return Optional.empty();
			}
			String normalized = normalizePath(path);
			FeelSourceMap exact = feelMaps.get(normalized);
			if (exact != null) {
				return Optional.of(exact);
			}
			// Fallback: prefix match for nested FEEL sub-paths
			for (var entry : feelMaps.entrySet()) {
				if (normalized.startsWith(entry.getKey())) {
					return Optional.of(entry.getValue());
				}
			}
			return Optional.empty();
		}

		public Optional<SourceSpan> elementSpan(String path) {
			if (path == null) {
				return Optional.empty();
			}
			String normalized = normalizePath(path);
			SourceSpan exact = elementSpans.get(normalized);
			if (exact != null) {
				return Optional.of(exact);
			}
			// Fallback: match by longest element prefix (e.g. "drgElement[Foo]" for
			// "drgElement[Foo].logic.literalExpression")
			String bestKey = null;
			for (String key : elementSpans.keySet()) {
				if (normalized.startsWith(key) && (bestKey == null || key.length() > bestKey.length())) {
					bestKey = key;
				}
			}
			return bestKey == null ? Optional.empty() : Optional.of(elementSpans.get(bestKey));
		}

		private static String normalizePath(String path) {
			String normalized = path.replace('/', '.');
			if (normalized.startsWith("definitions.")) {
				normalized = normalized.substring("definitions.".length());
			}
			return normalized;
		}

		public Optional<SourceSpan> importSpan(int importIndex) {
			if (importIndex < 0 || importIndex >= importSpans.size()) {
				return Optional.empty();
			}
			return Optional.of(importSpans.get(importIndex));
		}

		public SourceSpan.LspRange toLspRange(SourceSpan span) {
			return lineIndex.toLspRange(span);
		}
	}
}
