package io.finmsg.dmn.compiler.fixture;

import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Exact-value JSON &lt;-&gt; FEEL runtime codec ({@code R16-12}).
 *
 * <p>
 * Preserves arbitrary-precision {@link BigDecimal} values (never truncating via
 * IEEE-754 {@code double}), distinguishes explicit {@code null} entries from
 * missing keys, handles nested lists/contexts recursively, and round-trips
 * tagged temporal values ({@code $dmnType}: {@code decimal}, {@code date},
 * {@code time}, {@code dateTime}, {@code duration}).
 */
public final class DmnValueCodec {

	public static final String TYPE_KEY = "$dmnType";
	public static final String VALUE_KEY = "value";

	private DmnValueCodec() {
	}

	/**
	 * Decodes a parsed JSON value (from {@code SimpleJsonParser} or
	 * {@code JsonCodec}) into an exact FEEL runtime value.
	 */
	public static Object decode(Object raw, String fieldPath) {
		if (raw == null || raw instanceof Boolean || raw instanceof String || raw instanceof BigDecimal) {
			return raw;
		}
		if (raw instanceof Number n) {
			if (n instanceof Long || n instanceof Integer || n instanceof Short || n instanceof Byte) {
				return BigDecimal.valueOf(n.longValue());
			}
			return new BigDecimal(n.toString());
		}
		if (raw instanceof List<?> list) {
			List<Object> out = new ArrayList<>(list.size());
			for (int i = 0; i < list.size(); i++) {
				out.add(decode(list.get(i), fieldPath + "[" + i + "]"));
			}
			return out;
		}
		if (raw instanceof Map<?, ?> map) {
			if (map.containsKey(TYPE_KEY)) {
				return decodeTagged(map, fieldPath);
			}
			Map<String, Object> out = new LinkedHashMap<>();
			for (var entry : map.entrySet()) {
				String k = String.valueOf(entry.getKey());
				String childPath = fieldPath == null || fieldPath.isEmpty() ? k : fieldPath + "." + k;
				out.put(k, decode(entry.getValue(), childPath));
			}
			return out;
		}
		return raw;
	}

	private static Object decodeTagged(Map<?, ?> map, String fieldPath) {
		Object typeObj = map.get(TYPE_KEY);
		if (!(typeObj instanceof String typeName) || typeName.isBlank()) {
			throw new IllegalArgumentException(
					"Invalid " + TYPE_KEY + " at '" + fieldPath + "': expected non-blank string");
		}
		Object valObj = map.get(VALUE_KEY);
		if (!(valObj instanceof String rawVal) || rawVal.isBlank()) {
			throw new IllegalArgumentException("Invalid tagged value for " + typeName + " at '" + fieldPath
					+ "': expected non-blank string 'value'");
		}
		if (map.size() > 2) {
			throw new IllegalArgumentException("Unexpected extra keys in tagged " + TYPE_KEY + " object at '"
					+ fieldPath + "': only '$dmnType' and 'value' are allowed");
		}
		try {
			return switch (typeName) {
				case "decimal" -> new BigDecimal(rawVal);
				case "date" -> LocalDate.parse(rawVal);
				case "time" -> parseTime(rawVal);
				case "dateTime" -> parseDateTime(rawVal);
				case "duration" -> parseDuration(rawVal);
				default -> throw new IllegalArgumentException(
						"Unsupported " + TYPE_KEY + " '" + typeName + "' at '" + fieldPath + "'");
			};
		} catch (NumberFormatException | DateTimeParseException ex) {
			throw new IllegalArgumentException(
					"Malformed " + typeName + " value '" + rawVal + "' at '" + fieldPath + "': " + ex.getMessage(), ex);
		}
	}

	private static Object parseTime(String raw) {
		if (raw.contains("Z") || raw.contains("z") || raw.contains("+") || raw.lastIndexOf('-') > 2) {
			return OffsetTime.parse(raw);
		}
		return LocalTime.parse(raw);
	}

	private static Object parseDateTime(String raw) {
		if (raw.contains("[")) {
			return ZonedDateTime.parse(raw);
		}
		int tIdx = raw.indexOf('T');
		if (tIdx >= 0) {
			String timePart = raw.substring(tIdx + 1);
			if (timePart.endsWith("Z") || timePart.endsWith("z") || timePart.contains("+") || timePart.contains("-")) {
				return OffsetDateTime.parse(raw);
			}
		}
		return LocalDateTime.parse(raw);
	}

	private static Object parseDuration(String raw) {
		String upper = raw.toUpperCase(Locale.ROOT);
		if (upper.contains("T") || (upper.contains("D") && !upper.contains("Y") && !upper.contains("M"))) {
			return Duration.parse(raw);
		}
		return Period.parse(raw);
	}

	/**
	 * Converts a FEEL runtime value to a lossless JSON-ready Java structure
	 * ({@code null}, {@code Boolean}, {@code String}, {@link BigDecimal},
	 * {@code List}, or {@code Map} with {@code $dmnType} tags for temporals).
	 */
	public static Object toExactJsonObject(Object value) {
		if (value == null || value instanceof Boolean || value instanceof String) {
			return value;
		}
		if (value instanceof BigDecimal bd) {
			return normalizeDecimal(bd);
		}
		if (value instanceof Number n) {
			if (n instanceof Long || n instanceof Integer || n instanceof Short || n instanceof Byte) {
				return BigDecimal.valueOf(n.longValue());
			}
			return normalizeDecimal(new BigDecimal(n.toString()));
		}
		if (value instanceof LocalDate d) {
			return tagged("date", DateTimeFormatter.ISO_LOCAL_DATE.format(d));
		}
		if (value instanceof OffsetTime ot) {
			return tagged("time", DateTimeFormatter.ISO_OFFSET_TIME.format(ot));
		}
		if (value instanceof LocalTime lt) {
			return tagged("time", DateTimeFormatter.ISO_LOCAL_TIME.format(lt));
		}
		if (value instanceof ZonedDateTime zdt) {
			return tagged("dateTime", DateTimeFormatter.ISO_ZONED_DATE_TIME.format(zdt));
		}
		if (value instanceof OffsetDateTime odt) {
			return tagged("dateTime", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(odt));
		}
		if (value instanceof LocalDateTime ldt) {
			return tagged("dateTime", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(ldt));
		}
		if (value instanceof Period p) {
			return tagged("duration", p.toString());
		}
		if (value instanceof Duration dur) {
			return tagged("duration", dur.toString());
		}
		if (value instanceof List<?> list) {
			List<Object> out = new ArrayList<>(list.size());
			for (Object item : list) {
				out.add(toExactJsonObject(item));
			}
			return out;
		}
		if (value instanceof Map<?, ?> map) {
			Map<String, Object> out = new LinkedHashMap<>();
			for (var e : map.entrySet()) {
				out.put(String.valueOf(e.getKey()), toExactJsonObject(e.getValue()));
			}
			return out;
		}
		return value.toString();
	}

	/**
	 * Encodes any FEEL runtime value into canonical, lossless JSON text.
	 */
	public static String encodeJson(Object value) {
		StringBuilder sb = new StringBuilder();
		appendJson(sb, toExactJsonObject(value));
		return sb.toString();
	}

	public static void appendJson(StringBuilder sb, Object value) {
		if (value == null) {
			sb.append("null");
		} else if (value instanceof Boolean b) {
			sb.append(b.booleanValue());
		} else if (value instanceof BigDecimal bd) {
			sb.append(normalizeDecimal(bd).toPlainString());
		} else if (value instanceof Number n) {
			sb.append(n);
		} else if (value instanceof String s) {
			appendJsonString(sb, s);
		} else if (value instanceof List<?> list) {
			sb.append('[');
			for (int i = 0; i < list.size(); i++) {
				if (i > 0) {
					sb.append(',');
				}
				appendJson(sb, list.get(i));
			}
			sb.append(']');
		} else if (value instanceof Map<?, ?> map) {
			sb.append('{');
			boolean first = true;
			for (var e : map.entrySet()) {
				if (!first) {
					sb.append(',');
				}
				first = false;
				appendJsonString(sb, String.valueOf(e.getKey()));
				sb.append(':');
				appendJson(sb, e.getValue());
			}
			sb.append('}');
		} else {
			appendJsonString(sb, value.toString());
		}
	}

	public static String canonicalString(Object value) {
		if (value == null) {
			return "null";
		}
		if (value instanceof BigDecimal bd) {
			return normalizeDecimal(bd).toPlainString();
		}
		if (value instanceof LocalDate d) {
			return DateTimeFormatter.ISO_LOCAL_DATE.format(d);
		}
		if (value instanceof OffsetTime ot) {
			return DateTimeFormatter.ISO_OFFSET_TIME.format(ot);
		}
		if (value instanceof LocalTime lt) {
			return DateTimeFormatter.ISO_LOCAL_TIME.format(lt);
		}
		if (value instanceof ZonedDateTime zdt) {
			return DateTimeFormatter.ISO_ZONED_DATE_TIME.format(zdt);
		}
		if (value instanceof OffsetDateTime odt) {
			return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(odt);
		}
		if (value instanceof LocalDateTime ldt) {
			return DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(ldt);
		}
		return value.toString();
	}

	private static BigDecimal normalizeDecimal(BigDecimal bd) {
		if (bd.compareTo(BigDecimal.ZERO) == 0) {
			return BigDecimal.ZERO;
		}
		BigDecimal stripped = bd.stripTrailingZeros();
		if (stripped.scale() < 0) {
			return stripped.setScale(0);
		}
		return stripped;
	}

	private static Map<String, Object> tagged(String type, String value) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put(TYPE_KEY, type);
		m.put(VALUE_KEY, value);
		return m;
	}

	private static void appendJsonString(StringBuilder sb, String value) {
		sb.append('"');
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
				case '"' -> sb.append("\\\"");
				case '\\' -> sb.append("\\\\");
				case '\b' -> sb.append("\\b");
				case '\f' -> sb.append("\\f");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\t' -> sb.append("\\t");
				default -> {
					if (c < 0x20) {
						sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
					} else {
						sb.append(c);
					}
				}
			}
		}
		sb.append('"');
	}
}
