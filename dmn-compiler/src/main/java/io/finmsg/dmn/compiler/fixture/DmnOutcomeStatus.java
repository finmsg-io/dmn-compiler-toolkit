package io.finmsg.dmn.compiler.fixture;

/**
 * Standardized {@code dmn.outcome/1} status codes shared across CLI exit codes,
 * structured CLI JSON envelopes, and MCP tool responses ({@code R16-12}).
 */
public enum DmnOutcomeStatus {
	OK(0, "OK"), REGRESSION_OR_TEST_FAILURE(1, "REGRESSION_OR_TEST_FAILURE"), COMPILE_ERROR(2,
			"COMPILE_ERROR"), MALFORMED_FIXTURE_OR_USAGE(3,
					"MALFORMED_FIXTURE_OR_USAGE"), TARGET_UNSUPPORTED(4, "TARGET_UNSUPPORTED");

	public static final String SCHEMA_VERSION = "dmn.outcome/1";

	private final int exitCode;
	private final String code;

	DmnOutcomeStatus(int exitCode, String code) {
		this.exitCode = exitCode;
		this.code = code;
	}

	public int exitCode() {
		return exitCode;
	}

	public String code() {
		return code;
	}
}
