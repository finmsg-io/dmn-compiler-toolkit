package io.finmsg.dmn.generator.flinksql;

import io.finmsg.dmn.ir.RuntimeField;
import io.finmsg.dmn.ir.RuntimeType;
import io.finmsg.dmn.ir.RuntimeTypeKind;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.flink.types.Row;

/**
 * Pure-SQL literal emitter and decoder for lossless native Apache Flink SQL
 * transport (0 UDFs).
 *
 * <p>
 * Standard SQL scalar types ({@code BOOLEAN}, bounded {@code DECIMAL(38,10)},
 * {@code STRING}, {@code DATE}), typed {@code ARRAY<...>}, and typed
 * {@code ROW<...>} are emitted and decoded natively; FEEL values without a
 * lossless native Flink SQL column type (arbitrary-precision
 * {@code BigDecimal}, negative-year {@code LocalDate}, {@code OffsetTime},
 * {@code ZonedDateTime}, {@code Period}, {@code Duration}, mixed {@code List},
 * dynamic {@code Map}) are emitted as pure SQL {@code STRING} literals prefixed
 * with {@value #ENCODED_PREFIX} and decoded client-side — zero UDFs, zero
 * precision loss.
 */
public final class FlinkSqlNativeCodec {

	public static final String ENCODED_PREFIX = "__DMN_FEEL_V1__:";

	private FlinkSqlNativeCodec() {
	}

	public static String toSqlLiteral(Object value, RuntimeType targetType, DmnFlinkSqlGeneratorOptions options) {
		if (value == null) {
			return switch (targetType.kind()) {
				case BOOLEAN -> "CAST(NULL AS BOOLEAN)";
				case NUMBER -> "CAST(NULL AS " + options.decimalTypeSql() + ")";
				case DATE -> "CAST(NULL AS DATE)";
				default -> "CAST(NULL AS STRING)";
			};
		}
		if (value instanceof Boolean b && targetType.kind() == RuntimeTypeKind.BOOLEAN) {
			return b ? "TRUE" : "FALSE";
		}
		if (value instanceof BigDecimal bd && targetType.kind() == RuntimeTypeKind.NUMBER && bd.precision() <= 28
				&& bd.scale() >= 0 && bd.scale() <= options.decimalScale()) {
			return "CAST(" + bd.toPlainString() + " AS " + options.decimalTypeSql() + ")";
		}
		if (value instanceof String s && targetType.kind() == RuntimeTypeKind.STRING && !s.startsWith(ENCODED_PREFIX)) {
			return FlinkSqlTypeMapper.quoteStringLiteral(s);
		}
		if (value instanceof LocalDate d && targetType.kind() == RuntimeTypeKind.DATE && d.getYear() >= 1
				&& d.getYear() <= 9999) {
			return "DATE " + FlinkSqlTypeMapper.quoteStringLiteral(d.toString());
		}
		if (value instanceof List<?> list && targetType.kind() == RuntimeTypeKind.LIST
				&& targetType.elementType() != null && isNativeListOrRowType(targetType.elementType())
				&& list.stream().allMatch(e -> canEmitNative(e, targetType.elementType(), options))) {
			String elemTypeSql = FlinkSqlTypeMapper.toFlinkSqlType(targetType.elementType(), options);
			if (list.isEmpty()) {
				return "ARRAY_REMOVE(ARRAY[CAST(NULL AS " + elemTypeSql + ")], CAST(NULL AS " + elemTypeSql + "))";
			}
			java.util.StringJoiner sj = new java.util.StringJoiner(", ", "ARRAY[", "]");
			for (Object elem : list) {
				sj.add(toSqlLiteral(elem, targetType.elementType(), options));
			}
			return sj.toString();
		}
		if (value instanceof Map<?, ?> map && targetType.kind() == RuntimeTypeKind.CONTEXT
				&& !targetType.fieldLayout().isEmpty() && map.size() == targetType.fieldLayout().size()
				&& targetType.fieldLayout().stream().allMatch(f -> map.containsKey(f.name())
						&& isNativeListOrRowType(f.type()) && canEmitNative(map.get(f.name()), f.type(), options))) {
			java.util.StringJoiner sj = new java.util.StringJoiner(", ", "ROW(", ")");
			for (RuntimeField f : targetType.fieldLayout()) {
				sj.add(toSqlLiteral(map.get(f.name()), f.type(), options));
			}
			return "CAST(" + sj + " AS " + FlinkSqlTypeMapper.toFlinkSqlType(targetType, options) + ")";
		}
		return FlinkSqlTypeMapper.quoteStringLiteral(ENCODED_PREFIX + FlinkSqlFeelValueCodec.encodeValue(value));
	}

	private static boolean isNativeListOrRowType(RuntimeType type) {
		return switch (type.kind()) {
			case BOOLEAN, NUMBER, STRING, DATE -> true;
			case LIST -> type.elementType() != null && isNativeListOrRowType(type.elementType());
			case CONTEXT -> !type.fieldLayout().isEmpty()
					&& type.fieldLayout().stream().allMatch(f -> isNativeListOrRowType(f.type()));
			default -> false;
		};
	}

	private static boolean canEmitNative(Object value, RuntimeType type, DmnFlinkSqlGeneratorOptions options) {
		if (value == null) {
			return isNativeListOrRowType(type);
		}
		return switch (type.kind()) {
			case BOOLEAN -> value instanceof Boolean;
			case NUMBER -> value instanceof BigDecimal bd && bd.precision() <= 28 && bd.scale() >= 0
					&& bd.scale() <= options.decimalScale();
			case STRING -> value instanceof String s && !s.startsWith(ENCODED_PREFIX);
			case DATE -> value instanceof LocalDate d && d.getYear() >= 1 && d.getYear() <= 9999;
			case LIST ->
				value instanceof List<?> list && type.elementType() != null && isNativeListOrRowType(type.elementType())
						&& list.stream().allMatch(e -> canEmitNative(e, type.elementType(), options));
			case CONTEXT -> value instanceof Map<?, ?> map && !type.fieldLayout().isEmpty()
					&& map.size() == type.fieldLayout().size() && type.fieldLayout().stream().allMatch(
							f -> map.containsKey(f.name()) && canEmitNative(map.get(f.name()), f.type(), options));
			default -> false;
		};
	}

	public static Object fromFlinkValue(Object raw) {
		return fromFlinkValue(raw, null);
	}

	public static Object fromFlinkValue(Object raw, RuntimeType targetType) {
		if (raw == null) {
			return null;
		}
		if (raw instanceof String s && s.startsWith(ENCODED_PREFIX)) {
			Object decoded = FlinkSqlFeelValueCodec.decodeValue(s.substring(ENCODED_PREFIX.length()));
			if (decoded instanceof FlinkSqlFeelValueCodec.EncodedError err) {
				throw new RuntimeException(err.message());
			}
			return decoded;
		}
		if (raw instanceof Object[] arr) {
			RuntimeType elemType = (targetType != null && targetType.kind() == RuntimeTypeKind.LIST)
					? targetType.elementType()
					: null;
			List<Object> list = new ArrayList<>(arr.length);
			for (Object elem : arr) {
				list.add(fromFlinkValue(elem, elemType));
			}
			return list;
		}
		if (raw instanceof Row row) {
			Map<String, Object> map = new LinkedHashMap<>();
			Set<String> names = row.getFieldNames(true);
			if (targetType != null && targetType.kind() == RuntimeTypeKind.CONTEXT
					&& !targetType.fieldLayout().isEmpty()) {
				List<RuntimeField> fields = targetType.fieldLayout();
				if (names != null && !names.isEmpty()) {
					for (RuntimeField f : fields) {
						String key = f.name().isEmpty() ? FlinkSqlTypeMapper.EMPTY_KEY_SENTINEL : f.name();
						if (names.contains(key)) {
							map.put(f.name(), fromFlinkValue(row.getField(key), f.type()));
						}
					}
					for (String name : names) {
						String outName = FlinkSqlTypeMapper.EMPTY_KEY_SENTINEL.equals(name) ? "" : name;
						map.putIfAbsent(outName, fromFlinkValue(row.getField(name), null));
					}
					return map;
				}
				int arity = Math.min(row.getArity(), fields.size());
				for (int i = 0; i < arity; i++) {
					RuntimeField f = fields.get(i);
					map.put(f.name(), fromFlinkValue(row.getField(i), f.type()));
				}
				return map;
			}
			if (names != null && !names.isEmpty()) {
				for (String name : names) {
					String outName = FlinkSqlTypeMapper.EMPTY_KEY_SENTINEL.equals(name) ? "" : name;
					map.put(outName, fromFlinkValue(row.getField(name), null));
				}
				return map;
			}
			for (int i = 0; i < row.getArity(); i++) {
				map.put("f" + i, fromFlinkValue(row.getField(i), null));
			}
			return map;
		}
		if (targetType != null) {
			if (targetType.kind() == RuntimeTypeKind.TIME && raw instanceof String s) {
				try {
					return OffsetTime.parse(s);
				} catch (Exception ignored) {
					return LocalTime.parse(s);
				}
			}
			if (targetType.kind() == RuntimeTypeKind.DATE_TIME && raw instanceof String s) {
				try {
					return OffsetDateTime.parse(s);
				} catch (Exception ignored) {
					return LocalDateTime.parse(s);
				}
			}
			if ((targetType.kind() == RuntimeTypeKind.DAYS_TIME_DURATION
					|| targetType.kind() == RuntimeTypeKind.DURATION) && raw instanceof Number n) {
				BigDecimal bd = n instanceof BigDecimal b ? b : new BigDecimal(n.toString());
				long wholeSecs = bd.longValue();
				long nanos = bd.subtract(BigDecimal.valueOf(wholeSecs)).movePointRight(9).longValue();
				return Duration.ofSeconds(wholeSecs, nanos);
			}
			if (targetType.kind() == RuntimeTypeKind.YEARS_MONTHS_DURATION && raw instanceof Number n) {
				long totalMonths = n instanceof BigDecimal b ? b.longValue() : n.longValue();
				return Period.of((int) (totalMonths / 12), (int) (totalMonths % 12), 0);
			}
		}
		if (raw instanceof LocalTime || raw instanceof LocalDateTime || raw instanceof LocalDate) {
			return raw;
		}
		return raw;
	}
}
