package io.finmsg.dmn.generator.duckdb;

import io.finmsg.dmn.ir.RuntimeType;

/**
 * Maps DMN Runtime IR types to native DuckDB SQL types.
 */
public final class DuckDbTypeMapper {

	private DuckDbTypeMapper() {
	}

	public static String toDuckDbType(RuntimeType type, String decimalType) {
		if (type == null) {
			return "VARCHAR";
		}
		return switch (type.kind()) {
			case NUMBER -> decimalType;
			case STRING -> "VARCHAR";
			case BOOLEAN -> "BOOLEAN";
			case DATE -> "DATE";
			case TIME -> "TIME";
			case DATE_TIME -> "TIMESTAMP";
			case DURATION, DAYS_TIME_DURATION, YEARS_MONTHS_DURATION -> "INTERVAL";
			case LIST -> toDuckDbType(type.elementType(), decimalType) + "[]";
			case CONTEXT -> "JSON";
			default -> "VARCHAR";
		};
	}

	public static String quoteIdentifier(String name) {
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}
}
