package io.finmsg.dmn.frontend.dsl;

/**
 * Immutable source range within a {@code .decision} document.
 *
 * <p>
 * Line and column coordinates are 1-based Unicode code-point positions;
 * {@code startOffset} and {@code endOffset} are 0-based UTF-16 {@code char}
 * offsets into the source {@link String} ({@code startOffset <= endOffset}).
 * Use {@link SourceLineIndex#toLspRange(SourceSpan)} to obtain 0-based LSP 3.17
 * UTF-16 code-unit ranges.
 */
public record SourceSpan(int startLine, int startColumn, int endLine, int endColumn, int startOffset, int endOffset) {

	public SourceSpan {
		if (startLine < 1) {
			throw new IllegalArgumentException("startLine must be >= 1");
		}
		if (startColumn < 1) {
			throw new IllegalArgumentException("startColumn must be >= 1");
		}
		if (endLine < startLine) {
			throw new IllegalArgumentException("endLine must be >= startLine");
		}
		if (endColumn < 1 || (endLine == startLine && endColumn < startColumn)) {
			throw new IllegalArgumentException("endColumn must be >= startColumn on the same line");
		}
		if (startOffset < 0) {
			throw new IllegalArgumentException("startOffset must be >= 0");
		}
		if (endOffset < startOffset) {
			throw new IllegalArgumentException("endOffset must be >= startOffset");
		}
	}

	/**
	 * Point span at the given 1-based line and column (with 0-based offset 0 when
	 * raw offsets are unavailable).
	 */
	public static SourceSpan point(int line, int column) {
		return new SourceSpan(line, column, line, column, 0, 0);
	}

	/**
	 * Point span at the given 1-based line, 1-based column, and 0-based UTF-16
	 * offset.
	 */
	public static SourceSpan point(int line, int column, int offset) {
		return new SourceSpan(line, column, line, column, offset, offset);
	}

	/**
	 * 0-based LSP 3.17 range using UTF-16 code-unit character offsets per line.
	 */
	public record LspRange(int startLine, int startCharacter, int endLine, int endCharacter) {
	}

	@Override
	public String toString() {
		if (startLine == endLine && startColumn == endColumn) {
			return startLine + ":" + startColumn;
		}
		return startLine + ":" + startColumn + "-" + endLine + ":" + endColumn;
	}
}
