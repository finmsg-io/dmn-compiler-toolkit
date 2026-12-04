package io.finmsg.dmn.frontend.dsl;

import java.util.Objects;

/**
 * Source-positioned diagnostic produced while parsing or lowering a
 * {@code .decision} DSL model.
 */
public record DmnDslDiagnostic(String code, SourceSpan span, String message) {

	public DmnDslDiagnostic {
		Objects.requireNonNull(code, "code");
		Objects.requireNonNull(span, "span");
		Objects.requireNonNull(message, "message");
	}

	public DmnDslDiagnostic(String code, int line, int column, String message) {
		this(code, SourceSpan.point(line, column), message);
	}

	public int line() {
		return span.startLine();
	}

	public int column() {
		return span.startColumn();
	}

	@Override
	public String toString() {
		return "[" + code + "] line " + span + " - " + message;
	}
}
