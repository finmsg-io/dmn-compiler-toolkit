package io.finmsg.dmn.generator.duckdb;

import io.finmsg.dmn.ir.RuntimeType;
import io.finmsg.dmn.ir.RuntimeTypeKind;
import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Converts evaluated FEEL runtime values into exact, lossless DuckDB SQL
 * literal expressions for compile-time constant folding and TCK harness input
 * binding.
 */
public final class DuckDbNativeCodec {

	private DuckDbNativeCodec() {
	}

	public static String toDuckDbLiteral(Object value, RuntimeType targetType, String decimalType) {
		if (value == null) {
			return "CAST(NULL AS " + DuckDbTypeMapper.toDuckDbType(targetType, decimalType) + ")";
		}
		if (value instanceof Boolean b) {
			return b ? "TRUE" : "FALSE";
		}
		if (value instanceof BigDecimal bd) {
			return "CAST(" + bd.toPlainString() + " AS " + decimalType + ")";
		}
		if (value instanceof Number n) {
			return "CAST(" + new BigDecimal(n.toString()).toPlainString() + " AS " + decimalType + ")";
		}
		if (value instanceof String s) {
			return stringLiteral(s);
		}
		if (value instanceof LocalDate d) {
			return "DATE " + stringLiteral(d.toString());
		}
		if (value instanceof LocalDateTime ldt) {
			return "TIMESTAMP "
					+ stringLiteral(ldt.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")));
		}
		if (value instanceof OffsetDateTime odt) {
			return "TIMESTAMPTZ " + stringLiteral(
					odt.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")));
		}
		if (value instanceof ZonedDateTime zdt) {
			return "TIMESTAMPTZ " + stringLiteral(zdt.toOffsetDateTime()
					.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")));
		}
		if (value instanceof LocalTime lt) {
			return "TIME " + stringLiteral(lt.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")));
		}
		if (value instanceof OffsetTime ot) {
			return stringLiteral(ot.toString());
		}
		if (value instanceof Duration dur) {
			return stringLiteral(dur.toString());
		}
		if (value instanceof Period p) {
			return stringLiteral(p.toString());
		}
		if (value instanceof List<?> list) {
			if (list.isEmpty()) {
				return "CAST([] AS VARCHAR[])";
			}
			StringJoiner sj = new StringJoiner(", ", "LIST_VALUE(", ")");
			RuntimeType elType = targetType != null && targetType.elementType() != null
					? targetType.elementType()
					: RuntimeType.scalar(RuntimeTypeKind.ANY);
			for (Object el : list) {
				sj.add(toDuckDbLiteral(el, elType, decimalType));
			}
			return sj.toString();
		}
		if (value instanceof Map<?, ?> map) {
			if (map.isEmpty()) {
				return "json_object()";
			}
			StringJoiner sj = new StringJoiner(", ", "json_object(", ")");
			for (var entry : map.entrySet()) {
				sj.add(stringLiteral(String.valueOf(entry.getKey())));
				sj.add(toDuckDbLiteral(entry.getValue(), RuntimeType.scalar(RuntimeTypeKind.ANY), decimalType));
			}
			return sj.toString();
		}
		return stringLiteral(String.valueOf(value));
	}

	static String stringLiteral(String raw) {
		return "'" + raw.replace("'", "''") + "'";
	}
}
