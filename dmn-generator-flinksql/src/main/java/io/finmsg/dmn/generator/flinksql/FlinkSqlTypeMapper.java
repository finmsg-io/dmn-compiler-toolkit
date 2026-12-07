package io.finmsg.dmn.generator.flinksql;

import io.finmsg.dmn.ir.RuntimeField;
import io.finmsg.dmn.ir.RuntimeType;
import java.util.StringJoiner;

/** Maps DMN Runtime IR types to Apache Flink SQL DDL data types. */
final class FlinkSqlTypeMapper {

	private FlinkSqlTypeMapper() {
	}

	static String toFlinkSqlType(RuntimeType type, DmnFlinkSqlGeneratorOptions options) {
		return switch (type.kind()) {
			case BOOLEAN -> "BOOLEAN";
			case NUMBER -> options.decimalTypeSql();
			case STRING, ANY, NULL -> "STRING";
			case DATE -> "DATE";
			case TIME -> "TIME(3)";
			case DATE_TIME -> "TIMESTAMP(3)";
			case DURATION, DAYS_TIME_DURATION -> "STRING";
			case YEARS_MONTHS_DURATION -> "STRING";
			case LIST -> "ARRAY<" + toFlinkSqlType(type.elementType(), options) + ">";
			case CONTEXT -> {
				if (type.fieldLayout().isEmpty()) {
					yield "MAP<STRING, STRING>";
				}
				StringJoiner fields = new StringJoiner(", ", "ROW<", ">");
				for (RuntimeField field : type.fieldLayout()) {
					fields.add(quoteIdentifier(field.name()) + " " + toFlinkSqlType(field.type(), options));
				}
				yield fields.toString();
			}
			case RANGE, FUNCTION -> "STRING";
		};
	}

	static final String EMPTY_KEY_SENTINEL = "__dmn_empty_key__";

	static String quoteIdentifier(String raw) {
		if (raw == null || raw.isEmpty()) {
			return "`" + EMPTY_KEY_SENTINEL + "`";
		}
		return "`" + raw.replace("`", "``") + "`";
	}

	static String quoteStringLiteral(String raw) {
		return "'" + raw.replace("'", "''") + "'";
	}
}
