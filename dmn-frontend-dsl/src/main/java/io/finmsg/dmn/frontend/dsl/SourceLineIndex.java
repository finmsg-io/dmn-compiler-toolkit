package io.finmsg.dmn.frontend.dsl;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable line-offset index for a {@code .decision} source string, supporting
 * exact conversion between UTF-16 {@code char} offsets, 1-based Unicode
 * code-point {@link SourceSpan}s, and 0-based LSP 3.17 UTF-16
 * {@link SourceSpan.LspRange}s (including non-BMP surrogate pairs).
 */
public final class SourceLineIndex {
	private final String source;
	private final int[] lineStarts;
	private final int[] codePointToUtf16;

	public SourceLineIndex(String source) {
		this.source = Objects.requireNonNull(source, "source");
		this.lineStarts = computeLineStarts(source);
		this.codePointToUtf16 = computeCodePointMap(source);
	}

	private static int[] computeCodePointMap(String text) {
		int len = text.length();
		boolean hasSurrogate = false;
		for (int i = 0; i < len; i++) {
			if (Character.isHighSurrogate(text.charAt(i))) {
				hasSurrogate = true;
				break;
			}
		}
		if (!hasSurrogate) {
			return null;
		}
		int cpCount = text.codePointCount(0, len);
		int[] map = new int[cpCount + 1];
		int utf16 = 0;
		for (int cp = 0; cp < cpCount; cp++) {
			map[cp] = utf16;
			utf16 += Character.charCount(text.codePointAt(utf16));
		}
		map[cpCount] = len;
		return map;
	}

	/**
	 * Converts a 0-based Unicode code-point index (as produced by ANTLR4
	 * {@code CodePointCharStream}) into a 0-based UTF-16 {@code char} offset in
	 * {@code source}.
	 */
	public int codePointToUtf16Offset(int codePointIndex) {
		if (codePointToUtf16 == null) {
			return Math.max(0, Math.min(codePointIndex, source.length()));
		}
		int clamped = Math.max(0, Math.min(codePointIndex, codePointToUtf16.length - 1));
		return codePointToUtf16[clamped];
	}

	private static int[] computeLineStarts(String text) {
		int[] starts = new int[16];
		int count = 0;
		starts[count++] = 0;
		int len = text.length();
		for (int i = 0; i < len; i++) {
			char c = text.charAt(i);
			if (c == '\r') {
				if (i + 1 < len && text.charAt(i + 1) == '\n') {
					i++;
				}
				if (count == starts.length) {
					starts = Arrays.copyOf(starts, starts.length * 2);
				}
				starts[count++] = i + 1;
			} else if (c == '\n') {
				if (count == starts.length) {
					starts = Arrays.copyOf(starts, starts.length * 2);
				}
				starts[count++] = i + 1;
			}
		}
		return Arrays.copyOf(starts, count);
	}

	public int lineCount() {
		return lineStarts.length;
	}

	public int length() {
		return source.length();
	}

	/**
	 * Builds a {@link SourceSpan} for the half-open UTF-16 range
	 * {@code [startOffset, endOffset)}.
	 */
	public SourceSpan spanOf(int startOffset, int endOffset) {
		int clampedStart = Math.max(0, Math.min(startOffset, source.length()));
		int clampedEnd = Math.max(clampedStart, Math.min(endOffset, source.length()));
		int startLineIdx = lineIndexForOffset(clampedStart);
		int endLineIdx = lineIndexForOffset(clampedEnd);
		int startCol = codePointColumn(startLineIdx, clampedStart);
		int endCol = codePointColumn(endLineIdx, clampedEnd);
		return new SourceSpan(startLineIdx + 1, startCol, endLineIdx + 1, endCol, clampedStart, clampedEnd);
	}

	/**
	 * Builds a {@link SourceSpan} for an ANTLR inclusive code-point interval
	 * {@code [startIndex, stopIndex]}.
	 */
	public SourceSpan spanOfInclusive(int startIndex, int stopIndex) {
		int start = codePointToUtf16Offset(startIndex);
		int end = codePointToUtf16Offset(stopIndex + 1);
		return spanOf(start, Math.max(start, end));
	}

	/**
	 * Converts a {@link SourceSpan} into a 0-based LSP 3.17 UTF-16
	 * {@link SourceSpan.LspRange}.
	 */
	public SourceSpan.LspRange toLspRange(SourceSpan span) {
		Objects.requireNonNull(span, "span");
		int startLine0 = Math.max(0, Math.min(span.startLine() - 1, lineStarts.length - 1));
		int endLine0 = Math.max(startLine0, Math.min(span.endLine() - 1, lineStarts.length - 1));
		int startChar = utf16Character(startLine0, span.startOffset(), span.startColumn());
		int endChar = utf16Character(endLine0, span.endOffset(), span.endColumn());
		return new SourceSpan.LspRange(startLine0, startChar, endLine0, endChar);
	}

	/**
	 * Returns the UTF-16 offset for a 1-based {@code line} and 1-based code-point
	 * {@code column}.
	 */
	public int offsetOf(int line, int column) {
		int lineIdx = Math.max(0, Math.min(line - 1, lineStarts.length - 1));
		int start = lineStarts[lineIdx];
		int lineEnd = lineEndOffset(lineIdx);
		int targetCp = Math.max(0, column - 1);
		int pos = start;
		int cp = 0;
		while (pos < lineEnd && cp < targetCp) {
			pos = source.offsetByCodePoints(pos, 1);
			cp++;
		}
		return pos;
	}

	private int lineIndexForOffset(int offset) {
		int idx = Arrays.binarySearch(lineStarts, offset);
		if (idx >= 0) {
			return idx;
		}
		return Math.max(0, -idx - 2);
	}

	private int codePointColumn(int lineIdx, int offset) {
		int start = lineStarts[lineIdx];
		if (offset <= start) {
			return 1;
		}
		return source.codePointCount(start, offset) + 1;
	}

	private int utf16Character(int lineIdx, int offset, int fallbackColumn) {
		int lineStart = lineStarts[lineIdx];
		int lineEnd = lineEndOffset(lineIdx);
		if (offset >= lineStart && offset <= lineEnd) {
			return offset - lineStart;
		}
		return offsetOf(lineIdx + 1, fallbackColumn) - lineStart;
	}

	private int lineEndOffset(int lineIdx) {
		if (lineIdx + 1 < lineStarts.length) {
			int nextStart = lineStarts[lineIdx + 1];
			int end = nextStart;
			if (end > lineStarts[lineIdx] && source.charAt(end - 1) == '\n') {
				end--;
			}
			if (end > lineStarts[lineIdx] && source.charAt(end - 1) == '\r') {
				end--;
			}
			return end;
		}
		return source.length();
	}
}
