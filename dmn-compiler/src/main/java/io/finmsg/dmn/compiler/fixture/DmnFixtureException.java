package io.finmsg.dmn.compiler.fixture;

import java.util.OptionalInt;

/**
 * Structured fixture validation error carrying file, record index, and field
 * path so CLI and MCP clients report identical, actionable diagnostics
 * ({@code R16-12} / {@code R16-13}).
 */
public final class DmnFixtureException extends IllegalArgumentException {

	private final String file;
	private final Integer recordIndex;
	private final String fieldPath;

	public DmnFixtureException(String file, Integer recordIndex, String fieldPath, String detail) {
		super(formatMessage(file, recordIndex, fieldPath, detail));
		this.file = file == null ? "<inline>" : file;
		this.recordIndex = recordIndex;
		this.fieldPath = fieldPath == null ? "$" : fieldPath;
	}

	public DmnFixtureException(String file, Integer recordIndex, String fieldPath, String detail, Throwable cause) {
		super(formatMessage(file, recordIndex, fieldPath, detail), cause);
		this.file = file == null ? "<inline>" : file;
		this.recordIndex = recordIndex;
		this.fieldPath = fieldPath == null ? "$" : fieldPath;
	}

	public String file() {
		return file;
	}

	public OptionalInt recordIndex() {
		return recordIndex == null ? OptionalInt.empty() : OptionalInt.of(recordIndex);
	}

	public String fieldPath() {
		return fieldPath;
	}

	private static String formatMessage(String file, Integer recordIndex, String fieldPath, String detail) {
		StringBuilder sb = new StringBuilder();
		sb.append("Malformed fixture [file=").append(file == null ? "<inline>" : file);
		if (recordIndex != null) {
			sb.append(", record=").append(recordIndex);
		}
		if (fieldPath != null && !fieldPath.isBlank()) {
			sb.append(", field=").append(fieldPath);
		}
		sb.append("]: ").append(detail);
		return sb.toString();
	}
}
