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
		if (targetType != null && targetType.kind() == RuntimeTypeKind.LIST && !(value instanceof List<?>)) {
			RuntimeType elType = targetType.elementType() != null
					? targetType.elementType()
					: RuntimeType.scalar(RuntimeTypeKind.ANY);
			return "LIST_VALUE(" + toDuckDbLiteral(value, elType, decimalType) + ")";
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
			if (ldt.getYear() <= 0 || ldt.getNano() % 1_000 != 0) {
				return stringLiteral(ldt.toString());
			}
			return "TIMESTAMP " + stringLiteral(ldt.getNano() == 0
					? ldt.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
					: ldt.toString());
		}
		if (value instanceof OffsetDateTime odt) {
			if (odt.getYear() <= 0 || odt.getNano() % 1_000 != 0) {
				return stringLiteral(odt.toString());
			}
			return "TIMESTAMPTZ " + stringLiteral(odt.getNano() == 0
					? odt.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"))
					: odt.toString());
		}
		if (value instanceof ZonedDateTime zdt) {
			OffsetDateTime odt = zdt.toOffsetDateTime();
			if (odt.getYear() <= 0 || odt.getNano() % 1_000 != 0) {
				return stringLiteral(zdt.toString());
			}
			return "TIMESTAMPTZ " + stringLiteral(odt.getNano() == 0
					? odt.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"))
					: odt.toString());
		}
		if (value instanceof LocalTime lt) {
			if (lt.getNano() % 1_000 != 0) {
				return stringLiteral(lt.toString());
			}
			return "TIME " + stringLiteral(lt.getNano() == 0
					? lt.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
					: lt.toString());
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
				String sqlType = DuckDbTypeMapper.toDuckDbType(targetType, decimalType);
				if (!sqlType.endsWith("[]")) {
					sqlType = "VARCHAR[]";
				}
				return "CAST([] AS " + sqlType + ")";
			}
			if (isHeterogeneousList(list)) {
				StringJoiner sj = new StringJoiner(", ", "json_array(", ")");
				for (Object el : list) {
					sj.add(toDuckDbLiteral(el, RuntimeType.scalar(RuntimeTypeKind.ANY), decimalType));
				}
				return sj.toString();
			}
			StringJoiner sj = new StringJoiner(", ", "LIST_VALUE(", ")");
			RuntimeType elType = targetType != null && targetType.elementType() != null
					? targetType.elementType()
					: RuntimeType.scalar(RuntimeTypeKind.ANY);
			boolean hasNonNull = list.stream().anyMatch(java.util.Objects::nonNull);
			for (Object el : list) {
				sj.add(el == null && hasNonNull ? "NULL" : toDuckDbLiteral(el, elType, decimalType));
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

	private static boolean isHeterogeneousList(List<?> list) {
		String firstCat = null;
		for (Object el : list) {
			if (el == null) {
				continue;
			}
			String cat = runtimeCategory(el);
			if (firstCat == null) {
				firstCat = cat;
			} else if (!firstCat.equals(cat)) {
				return true;
			}
		}
		return false;
	}

	private static String runtimeCategory(Object el) {
		if (el instanceof Boolean) {
			return "BOOL";
		}
		if (el instanceof Number) {
			return "NUM";
		}
		if (el instanceof String) {
			return "STR";
		}
		if (el instanceof List<?>) {
			return "LIST";
		}
		if (el instanceof Map<?, ?>) {
			return "CTX";
		}
		return el.getClass().getSimpleName();
	}

	static String stringLiteral(String raw) {
		return "'" + raw.replace("'", "''") + "'";
	}
}
