package io.finmsg.dmn.integration.kafkastreams;

import io.finmsg.dmn.runtime.DmnRuntime;
import io.finmsg.dmn.runtime.RuntimeContextValue;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Zero-dependency exact-value JSON &lt;-&gt; FEEL runtime codec aligned with
 * {@code DmnValueCodec} and
 * {@code docs/assets/exact-value-codec-vectors-v1.json} (ADR-0022).
 *
 * <p>
 * Parses JSON numbers directly into {@link BigDecimal} and serializes via
 * {@link BigDecimal#toPlainString()}, preserves explicit {@code null} entries
 * distinctly from absent keys, and losslessly round-trips {@code $dmnType}
 * tagged {@code decimal}, {@code date}, {@code time}, {@code dateTime}, and
 * {@code duration} values.
 */
public final class DmnLosslessJsonCodec {

	public static final String TYPE_KEY = "$dmnType";
	public static final String VALUE_KEY = "value";

	private DmnLosslessJsonCodec() {
	}

	/**
	 * Parses a UTF-8 JSON object into a lossless FEEL input map.
	 */
	public static Map<String, Object> decodeObject(String json) {
		if (json == null || json.isBlank()) {
			throw new DmnRecordCodecException("Expected non-blank JSON object payload", "$");
		}
		Object parsed = parseRaw(json);
		if (!(parsed instanceof Map<?, ?> rawMap)) {
			throw new DmnRecordCodecException("Expected top-level JSON object, found "
					+ (parsed == null ? "null" : parsed.getClass().getSimpleName()), "$");
		}
		if (rawMap.containsKey(TYPE_KEY)) {
			throw new DmnRecordCodecException("Top-level input payload cannot be a tagged $dmnType scalar", "$");
		}
		@SuppressWarnings("unchecked")
		Map<String, Object> decoded = (Map<String, Object>) decodeValue(rawMap, "");
		return decoded;
	}

	/**
	 * Parses any valid JSON value into an exact FEEL runtime value.
	 */
	public static Object decodeAny(String json) {
		if (json == null || json.isBlank()) {
			throw new DmnRecordCodecException("Expected non-blank JSON payload", "$");
		}
		return decodeValue(parseRaw(json), "$");
	}

	/**
	 * Parses a UTF-8 JSON representation of a {@link DmnOutcomeEnvelope}.
	 */
	public static DmnOutcomeEnvelope decodeEnvelope(String json) {
		Map<String, Object> map = decodeObject(json);
		Object contractObj = map.get("contractVersion");
		if (!(contractObj instanceof String contractVersion) || contractVersion.isBlank()) {
			throw new DmnRecordCodecException("Missing or invalid contractVersion", "contractVersion");
		}
		Object statusObj = map.get("status");
		if (!(statusObj instanceof String statusStr)) {
			throw new DmnRecordCodecException("Missing or invalid status", "status");
		}
		DmnOutcomeStatus status;
		try {
			status = DmnOutcomeStatus.valueOf(statusStr);
		} catch (IllegalArgumentException ex) {
			throw new DmnRecordCodecException("Unknown dmn.outcome/1 status '" + statusStr + "'", "status", ex);
		}
		String modelDigest = map.get("modelDigest") instanceof String s ? s : null;
		String modelVersion = map.get("modelVersion") instanceof String s ? s : null;
		String decisionName = map.get("decisionName") instanceof String s ? s : "*";
		Object result = map.get("result");
		DmnOutcomeError error = null;
		if (map.get("error") instanceof Map<?, ?> errMap) {
			String code = errMap.get("code") instanceof String s ? s : status.name();
			String msg = errMap.get("message") instanceof String s ? s : "";
			String fp = errMap.get("fieldPath") instanceof String s ? s : null;
			error = new DmnOutcomeError(code, msg, fp);
		}
		List<Map<String, Object>> trace = null;
		if (map.get("trace") instanceof List<?> rawTrace) {
			List<Map<String, Object>> list = new ArrayList<>(rawTrace.size());
			for (Object item : rawTrace) {
				if (item instanceof Map<?, ?> m) {
					Map<String, Object> copy = new LinkedHashMap<>();
					for (var e : m.entrySet()) {
						copy.put(String.valueOf(e.getKey()), e.getValue());
					}
					list.add(copy);
				}
			}
			trace = list;
		}
		return new DmnOutcomeEnvelope(contractVersion, status, modelDigest, modelVersion, decisionName, result, error,
				trace);
	}

	/**
	 * Serializes a FEEL value, map, list, or {@link DmnOutcomeEnvelope} into
	 * lossless UTF-8 JSON bytes.
	 */
	public static byte[] encodeBytes(Object value) {
		return encode(value).getBytes(StandardCharsets.UTF_8);
	}

	/**
	 * Serializes a FEEL value, map, list, or {@link DmnOutcomeEnvelope} into a
	 * lossless JSON string.
	 */
	public static String encode(Object value) {
		StringBuilder sb = new StringBuilder(128);
		writeJson(sb, value);
		return sb.toString();
	}

	private static Object decodeValue(Object raw, String fieldPath) {
		if (raw == null || raw instanceof Boolean || raw instanceof String || raw instanceof BigDecimal) {
			return raw;
		}
		if (raw instanceof List<?> list) {
			List<Object> out = new ArrayList<>(list.size());
			for (int i = 0; i < list.size(); i++) {
				String child = fieldPath.isEmpty() ? "[" + i + "]" : fieldPath + "[" + i + "]";
				out.add(decodeValue(list.get(i), child));
			}
			return out;
		}
		if (raw instanceof Map<?, ?> map) {
			if (map.containsKey(TYPE_KEY)) {
				return decodeTagged(map, fieldPath);
			}
			Map<String, Object> out = new LinkedHashMap<>();
			for (var entry : map.entrySet()) {
				String key = String.valueOf(entry.getKey());
				String child = fieldPath.isEmpty() ? key : fieldPath + "." + key;
				out.put(key, decodeValue(entry.getValue(), child));
			}
			return out;
		}
		return raw;
	}

	private static Object decodeTagged(Map<?, ?> map, String fieldPath) {
		Object typeObj = map.get(TYPE_KEY);
		if (!(typeObj instanceof String typeName) || typeName.isBlank()) {
			throw new DmnRecordCodecException(
					"Invalid " + TYPE_KEY + " at '" + fieldPath + "': expected non-blank string", fieldPath);
		}
		Object valObj = map.get(VALUE_KEY);
		if (!(valObj instanceof String rawVal) || rawVal.isBlank()) {
			throw new DmnRecordCodecException("Invalid tagged value for " + typeName + " at '" + fieldPath
					+ "': expected non-blank string 'value'", fieldPath);
		}
		if (map.size() > 2) {
			throw new DmnRecordCodecException("Unexpected extra keys in tagged " + TYPE_KEY + " object at '" + fieldPath
					+ "': only '$dmnType' and 'value' are allowed", fieldPath);
		}
		try {
			return switch (typeName) {
				case "decimal" -> new BigDecimal(rawVal);
				case "date" -> LocalDate.parse(rawVal);
				case "time" -> parseTime(rawVal);
				case "dateTime" -> parseDateTime(rawVal);
				case "duration" -> parseDuration(rawVal);
				default -> throw new DmnRecordCodecException(
						"Unsupported " + TYPE_KEY + " '" + typeName + "' at '" + fieldPath + "'", fieldPath);
			};
		} catch (NumberFormatException | DateTimeParseException ex) {
			throw new DmnRecordCodecException(
					"Malformed " + typeName + " value '" + rawVal + "' at '" + fieldPath + "': " + ex.getMessage(),
					fieldPath, ex);
		}
	}

	private static Object parseTime(String raw) {
		int at = raw.indexOf('@');
		if (at > 0) {
			return new DmnRuntime.NamedZoneTime(LocalTime.parse(raw.substring(0, at)),
					java.time.ZoneId.of(raw.substring(at + 1)));
		}
		if (raw.contains("Z") || raw.contains("z") || raw.contains("+") || raw.lastIndexOf('-') > 2) {
			return OffsetTime.parse(raw);
		}
		return LocalTime.parse(raw);
	}

	private static Object parseDateTime(String raw) {
		int at = raw.indexOf('@');
		if (at > 0) {
			return new DmnRuntime.NamedZoneDateTime(LocalDateTime.parse(raw.substring(0, at)),
					java.time.ZoneId.of(raw.substring(at + 1)));
		}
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

	private static void writeJson(StringBuilder sb, Object value) {
		if (value == null) {
			sb.append("null");
		} else if (value instanceof DmnOutcomeEnvelope env) {
			writeJson(sb, env.toMap());
		} else if (value instanceof DmnOutcomeError err) {
			writeJson(sb, err.toMap());
		} else if (value instanceof Boolean b) {
			sb.append(b ? "true" : "false");
		} else if (value instanceof BigDecimal bd) {
			sb.append(bd.toPlainString());
		} else if (value instanceof Number n) {
			if (n instanceof Long || n instanceof Integer || n instanceof Short || n instanceof Byte) {
				sb.append(n.longValue());
			} else {
				sb.append(new BigDecimal(n.toString()).toPlainString());
			}
		} else if (value instanceof String s) {
			writeQuotedString(sb, s);
		} else if (value instanceof LocalDate d) {
			writeTagged(sb, "date", DateTimeFormatter.ISO_LOCAL_DATE.format(d));
		} else if (value instanceof OffsetTime ot) {
			writeTagged(sb, "time", DateTimeFormatter.ISO_OFFSET_TIME.format(ot));
		} else if (value instanceof LocalTime lt) {
			writeTagged(sb, "time", DateTimeFormatter.ISO_LOCAL_TIME.format(lt));
		} else if (value instanceof DmnRuntime.NamedZoneTime nzt) {
			writeTagged(sb, "time", nzt.toString());
		} else if (value instanceof ZonedDateTime zdt) {
			writeTagged(sb, "dateTime", DateTimeFormatter.ISO_ZONED_DATE_TIME.format(zdt));
		} else if (value instanceof OffsetDateTime odt) {
			writeTagged(sb, "dateTime", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(odt));
		} else if (value instanceof LocalDateTime ldt) {
			writeTagged(sb, "dateTime", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(ldt));
		} else if (value instanceof DmnRuntime.NamedZoneDateTime nzdt) {
			writeTagged(sb, "dateTime", nzdt.toString());
		} else if (value instanceof Duration dur) {
			writeTagged(sb, "duration", dur.toString());
		} else if (value instanceof Period per) {
			writeTagged(sb, "duration", per.toString());
		} else if (value instanceof RuntimeContextValue ctx) {
			writeMap(sb, ctx.namedFields());
		} else if (value instanceof Map<?, ?> map) {
			writeMap(sb, map);
		} else if (value instanceof List<?> list) {
			sb.append('[');
			for (int i = 0; i < list.size(); i++) {
				if (i > 0) {
					sb.append(',');
				}
				writeJson(sb, list.get(i));
			}
			sb.append(']');
		} else {
			writeQuotedString(sb, String.valueOf(value));
		}
	}

	private static void writeMap(StringBuilder sb, Map<?, ?> map) {
		sb.append('{');
		boolean first = true;
		for (var entry : map.entrySet()) {
			if (!first) {
				sb.append(',');
			}
			first = false;
			writeQuotedString(sb, String.valueOf(entry.getKey()));
			sb.append(':');
			writeJson(sb, entry.getValue());
		}
		sb.append('}');
	}

	private static void writeTagged(StringBuilder sb, String type, String value) {
		sb.append("{\"$dmnType\":");
		writeQuotedString(sb, type);
		sb.append(",\"value\":");
		writeQuotedString(sb, value);
		sb.append('}');
	}

	private static void writeQuotedString(StringBuilder sb, String s) {
		sb.append('"');
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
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
						sb.append(String.format("\\u%04x", (int) c));
					} else {
						sb.append(c);
					}
				}
			}
		}
		sb.append('"');
	}

	private static Object parseRaw(String json) {
		Parser parser = new Parser(json);
		Object value = parser.parseValue();
		parser.skipWhitespace();
		if (!parser.eof()) {
			throw new DmnRecordCodecException("Unexpected trailing token at offset " + parser.pos, "$");
		}
		return value;
	}

	private static final class Parser {
		private final String src;
		private final int len;
		private int pos;

		Parser(String src) {
			this.src = src;
			this.len = src.length();
		}

		boolean eof() {
			return pos >= len;
		}

		void skipWhitespace() {
			while (pos < len) {
				char c = src.charAt(pos);
				if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
					pos++;
				} else {
					break;
				}
			}
		}

		Object parseValue() {
			skipWhitespace();
			if (eof()) {
				throw new DmnRecordCodecException("Unexpected end of JSON input", "$");
			}
			char c = src.charAt(pos);
			return switch (c) {
				case '{' -> parseObject();
				case '[' -> parseArray();
				case '"' -> parseString();
				case 't' -> parseLiteral("true", Boolean.TRUE);
				case 'f' -> parseLiteral("false", Boolean.FALSE);
				case 'n' -> parseLiteral("null", null);
				default -> {
					if (c == '-' || (c >= '0' && c <= '9')) {
						yield parseNumber();
					}
					throw new DmnRecordCodecException("Unexpected character '" + c + "' at offset " + pos, "$");
				}
			};
		}

		private Map<String, Object> parseObject() {
			pos++; // '{'
			Map<String, Object> map = new LinkedHashMap<>();
			skipWhitespace();
			if (!eof() && src.charAt(pos) == '}') {
				pos++;
				return map;
			}
			while (true) {
				skipWhitespace();
				if (eof() || src.charAt(pos) != '"') {
					throw new DmnRecordCodecException("Expected string key at offset " + pos, "$");
				}
				String key = parseString();
				skipWhitespace();
				if (eof() || src.charAt(pos) != ':') {
					throw new DmnRecordCodecException("Expected ':' after key '" + key + "' at offset " + pos, key);
				}
				pos++;
				Object value = parseValue();
				map.put(key, value);
				skipWhitespace();
				if (eof()) {
					throw new DmnRecordCodecException("Unterminated JSON object", "$");
				}
				char sep = src.charAt(pos++);
				if (sep == '}') {
					return map;
				}
				if (sep != ',') {
					throw new DmnRecordCodecException("Expected ',' or '}' in JSON object at offset " + (pos - 1), "$");
				}
			}
		}

		private List<Object> parseArray() {
			pos++; // '['
			List<Object> list = new ArrayList<>();
			skipWhitespace();
			if (!eof() && src.charAt(pos) == ']') {
				pos++;
				return list;
			}
			while (true) {
				list.add(parseValue());
				skipWhitespace();
				if (eof()) {
					throw new DmnRecordCodecException("Unterminated JSON array", "$");
				}
				char sep = src.charAt(pos++);
				if (sep == ']') {
					return list;
				}
				if (sep != ',') {
					throw new DmnRecordCodecException("Expected ',' or ']' in JSON array at offset " + (pos - 1), "$");
				}
			}
		}

		private String parseString() {
			pos++; // '"'
			StringBuilder sb = new StringBuilder();
			while (!eof()) {
				char c = src.charAt(pos++);
				if (c == '"') {
					return sb.toString();
				}
				if (c == '\\') {
					if (eof()) {
						throw new DmnRecordCodecException("Unterminated escape sequence in string", "$");
					}
					char esc = src.charAt(pos++);
					switch (esc) {
						case '"' -> sb.append('"');
						case '\\' -> sb.append('\\');
						case '/' -> sb.append('/');
						case 'b' -> sb.append('\b');
						case 'f' -> sb.append('\f');
						case 'n' -> sb.append('\n');
						case 'r' -> sb.append('\r');
						case 't' -> sb.append('\t');
						case 'u' -> {
							if (pos + 4 > len) {
								throw new DmnRecordCodecException("Incomplete unicode escape in string", "$");
							}
							String hex = src.substring(pos, pos + 4);
							pos += 4;
							try {
								sb.append((char) Integer.parseInt(hex, 16));
							} catch (NumberFormatException ex) {
								throw new DmnRecordCodecException("Invalid unicode escape \\u" + hex, "$", ex);
							}
						}
						default -> throw new DmnRecordCodecException("Invalid escape character '\\" + esc + "'", "$");
					}
				} else if (c < 0x20) {
					throw new DmnRecordCodecException("Unescaped control character in JSON string", "$");
				} else {
					sb.append(c);
				}
			}
			throw new DmnRecordCodecException("Unterminated JSON string", "$");
		}

		private Object parseLiteral(String literal, Object result) {
			if (src.startsWith(literal, pos)) {
				pos += literal.length();
				return result;
			}
			throw new DmnRecordCodecException("Invalid JSON literal at offset " + pos, "$");
		}

		private BigDecimal parseNumber() {
			int start = pos;
			if (src.charAt(pos) == '-') {
				pos++;
			}
			if (eof() || !isDigit(src.charAt(pos))) {
				throw new DmnRecordCodecException("Invalid JSON number at offset " + start, "$");
			}
			if (src.charAt(pos) == '0') {
				pos++;
			} else {
				while (!eof() && isDigit(src.charAt(pos))) {
					pos++;
				}
			}
			if (!eof() && src.charAt(pos) == '.') {
				pos++;
				if (eof() || !isDigit(src.charAt(pos))) {
					throw new DmnRecordCodecException("Invalid fraction in JSON number at offset " + start, "$");
				}
				while (!eof() && isDigit(src.charAt(pos))) {
					pos++;
				}
			}
			if (!eof() && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
				pos++;
				if (!eof() && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
					pos++;
				}
				if (eof() || !isDigit(src.charAt(pos))) {
					throw new DmnRecordCodecException("Invalid exponent in JSON number at offset " + start, "$");
				}
				while (!eof() && isDigit(src.charAt(pos))) {
					pos++;
				}
			}
			String numText = src.substring(start, pos);
			try {
				return new BigDecimal(numText);
			} catch (NumberFormatException ex) {
				throw new DmnRecordCodecException("Invalid decimal '" + numText + "'", "$", ex);
			}
		}

		private static boolean isDigit(char c) {
			return c >= '0' && c <= '9';
		}
	}
}
