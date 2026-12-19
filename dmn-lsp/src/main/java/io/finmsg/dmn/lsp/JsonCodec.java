package io.finmsg.dmn.lsp;

import java.math.BigDecimal;
import java.util.*;

/**
 * Minimal, zero-dependency, deterministic JSON parser and serializer for
 * JSON-RPC 2.0 / LSP 3.17 messages.
 */
final class JsonCodec {

	private JsonCodec() {
	}

	static Object parse(String json) {
		Parser p = new Parser(Objects.requireNonNull(json, "json"));
		Object value = p.readValue();
		p.skipWs();
		if (!p.eof()) {
			throw new IllegalArgumentException("Trailing JSON content at index " + p.pos);
		}
		return value;
	}

	@SuppressWarnings("unchecked")
	static Map<String, Object> parseObject(String json) {
		Object v = parse(json);
		if (!(v instanceof Map<?, ?> map)) {
			throw new IllegalArgumentException("Expected JSON object");
		}
		return (Map<String, Object>) map;
	}

	static String stringify(Object value) {
		StringBuilder sb = new StringBuilder();
		writeValue(sb, value);
		return sb.toString();
	}

	private static void writeValue(StringBuilder sb, Object value) {
		if (value == null) {
			sb.append("null");
		} else if (value instanceof String s) {
			writeString(sb, s);
		} else if (value instanceof Boolean b) {
			sb.append(b.booleanValue());
		} else if (value instanceof BigDecimal bd) {
			sb.append(bd.toPlainString());
		} else if (value instanceof Number n) {
			sb.append(n);
		} else if (value instanceof Map<?, ?> map) {
			sb.append('{');
			boolean first = true;
			for (var entry : map.entrySet()) {
				if (!first) {
					sb.append(',');
				}
				first = false;
				writeString(sb, String.valueOf(entry.getKey()));
				sb.append(':');
				writeValue(sb, entry.getValue());
			}
			sb.append('}');
		} else if (value instanceof List<?> list) {
			sb.append('[');
			for (int i = 0; i < list.size(); i++) {
				if (i > 0) {
					sb.append(',');
				}
				writeValue(sb, list.get(i));
			}
			sb.append(']');
		} else {
			writeString(sb, String.valueOf(value));
		}
	}

	private static void writeString(StringBuilder sb, String s) {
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
						sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
					} else {
						sb.append(c);
					}
				}
			}
		}
		sb.append('"');
	}

	private static final class Parser {
		private final String s;
		private int pos;

		private Parser(String s) {
			this.s = s;
		}

		boolean eof() {
			return pos >= s.length();
		}

		void skipWs() {
			while (pos < s.length()) {
				char c = s.charAt(pos);
				if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
					pos++;
				} else {
					break;
				}
			}
		}

		Object readValue() {
			skipWs();
			if (eof()) {
				throw new IllegalArgumentException("Unexpected end of JSON");
			}
			char c = s.charAt(pos);
			return switch (c) {
				case '{' -> readObject();
				case '[' -> readArray();
				case '"' -> readString();
				case 't' -> readLiteral("true", Boolean.TRUE);
				case 'f' -> readLiteral("false", Boolean.FALSE);
				case 'n' -> readLiteral("null", null);
				default -> {
					if (c == '-' || (c >= '0' && c <= '9')) {
						yield readNumber();
					}
					throw new IllegalArgumentException("Unexpected char '" + c + "' at " + pos);
				}
			};
		}

		private Map<String, Object> readObject() {
			pos++; // '{'
			Map<String, Object> map = new LinkedHashMap<>();
			skipWs();
			if (!eof() && s.charAt(pos) == '}') {
				pos++;
				return map;
			}
			while (true) {
				skipWs();
				if (eof() || s.charAt(pos) != '"') {
					throw new IllegalArgumentException("Expected string key at " + pos);
				}
				String key = readString();
				skipWs();
				expect(':');
				Object val = readValue();
				map.put(key, val);
				skipWs();
				if (eof()) {
					throw new IllegalArgumentException("Unterminated JSON object");
				}
				char next = s.charAt(pos);
				if (next == '}') {
					pos++;
					return map;
				}
				expect(',');
			}
		}

		private List<Object> readArray() {
			pos++; // '['
			List<Object> list = new ArrayList<>();
			skipWs();
			if (!eof() && s.charAt(pos) == ']') {
				pos++;
				return list;
			}
			while (true) {
				list.add(readValue());
				skipWs();
				if (eof()) {
					throw new IllegalArgumentException("Unterminated JSON array");
				}
				char next = s.charAt(pos);
				if (next == ']') {
					pos++;
					return list;
				}
				expect(',');
			}
		}

		private String readString() {
			expect('"');
			StringBuilder sb = new StringBuilder();
			while (!eof()) {
				char c = s.charAt(pos++);
				if (c == '"') {
					return sb.toString();
				}
				if (c == '\\') {
					if (eof()) {
						throw new IllegalArgumentException("Unterminated escape");
					}
					char esc = s.charAt(pos++);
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
							if (pos + 4 > s.length()) {
								throw new IllegalArgumentException("Truncated unicode escape");
							}
							sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
							pos += 4;
						}
						default -> throw new IllegalArgumentException("Invalid escape \\" + esc);
					}
				} else {
					sb.append(c);
				}
			}
			throw new IllegalArgumentException("Unterminated JSON string");
		}

		private Object readLiteral(String lit, Object val) {
			if (!s.startsWith(lit, pos)) {
				throw new IllegalArgumentException("Expected " + lit + " at " + pos);
			}
			pos += lit.length();
			return val;
		}

		private Number readNumber() {
			int start = pos;
			if (s.charAt(pos) == '-') {
				pos++;
			}
			while (!eof() && Character.isDigit(s.charAt(pos))) {
				pos++;
			}
			boolean fp = false;
			if (!eof() && s.charAt(pos) == '.') {
				fp = true;
				pos++;
				while (!eof() && Character.isDigit(s.charAt(pos))) {
					pos++;
				}
			}
			if (!eof() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
				fp = true;
				pos++;
				if (!eof() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
					pos++;
				}
				while (!eof() && Character.isDigit(s.charAt(pos))) {
					pos++;
				}
			}
			String raw = s.substring(start, pos);
			if (fp) {
				return new BigDecimal(raw);
			}
			try {
				return Long.parseLong(raw);
			} catch (NumberFormatException overflow) {
				return new BigDecimal(raw);
			}
		}

		private void expect(char c) {
			if (eof() || s.charAt(pos) != c) {
				throw new IllegalArgumentException("Expected '" + c + "' at " + pos);
			}
			pos++;
		}
	}
}
