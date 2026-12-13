package io.finmsg.dmn.compiler.diff;

import java.math.BigDecimal;
import java.util.*;

/**
 * Minimal, zero-dependency RFC 8259 JSON parser preserving exact
 * {@link BigDecimal} numbers for FEEL-compatible CLI evaluation and policy
 * replay datasets.
 */
public final class SimpleJsonParser {
	private final String input;
	private int pos;

	private SimpleJsonParser(String input) {
		this.input = Objects.requireNonNull(input, "input");
	}

	public static Object parse(String json) {
		SimpleJsonParser p = new SimpleJsonParser(json);
		Object val = p.readValue();
		p.skipWs();
		if (p.pos != p.input.length()) {
			throw new IllegalArgumentException("Unexpected trailing JSON content at index " + p.pos);
		}
		return val;
	}

	private Object readValue() {
		skipWs();
		if (pos >= input.length()) {
			throw new IllegalArgumentException("Unexpected end of JSON input");
		}
		char c = input.charAt(pos);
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
				throw new IllegalArgumentException("Unexpected JSON character '" + c + "' at index " + pos);
			}
		};
	}

	private Map<String, Object> readObject() {
		expect('{');
		skipWs();
		Map<String, Object> map = new LinkedHashMap<>();
		if (peek('}')) {
			pos++;
			return map;
		}
		while (true) {
			skipWs();
			String key = readString();
			skipWs();
			expect(':');
			Object val = readValue();
			map.put(key, val);
			skipWs();
			if (peek(',')) {
				pos++;
			} else if (peek('}')) {
				pos++;
				return map;
			} else {
				throw new IllegalArgumentException("Expected ',' or '}' at index " + pos);
			}
		}
	}

	private List<Object> readArray() {
		expect('[');
		skipWs();
		List<Object> list = new ArrayList<>();
		if (peek(']')) {
			pos++;
			return list;
		}
		while (true) {
			list.add(readValue());
			skipWs();
			if (peek(',')) {
				pos++;
			} else if (peek(']')) {
				pos++;
				return list;
			} else {
				throw new IllegalArgumentException("Expected ',' or ']' at index " + pos);
			}
		}
	}

	private String readString() {
		expect('"');
		StringBuilder sb = new StringBuilder();
		while (pos < input.length()) {
			char c = input.charAt(pos++);
			if (c == '"') {
				return sb.toString();
			}
			if (c == '\\') {
				if (pos >= input.length()) {
					throw new IllegalArgumentException("Unterminated escape sequence");
				}
				char esc = input.charAt(pos++);
				switch (esc) {
					case '"', '\\', '/' -> sb.append(esc);
					case 'b' -> sb.append('\b');
					case 'f' -> sb.append('\f');
					case 'n' -> sb.append('\n');
					case 'r' -> sb.append('\r');
					case 't' -> sb.append('\t');
					case 'u' -> {
						if (pos + 4 > input.length()) {
							throw new IllegalArgumentException("Invalid unicode escape");
						}
						sb.append((char) Integer.parseInt(input.substring(pos, pos + 4), 16));
						pos += 4;
					}
					default -> throw new IllegalArgumentException("Invalid JSON escape \\" + esc);
				}
			} else {
				sb.append(c);
			}
		}
		throw new IllegalArgumentException("Unterminated JSON string");
	}

	private BigDecimal readNumber() {
		int start = pos;
		if (peek('-'))
			pos++;
		while (pos < input.length() && Character.isDigit(input.charAt(pos)))
			pos++;
		if (peek('.')) {
			pos++;
			while (pos < input.length() && Character.isDigit(input.charAt(pos)))
				pos++;
		}
		if (peek('e') || peek('E')) {
			pos++;
			if (peek('+') || peek('-'))
				pos++;
			while (pos < input.length() && Character.isDigit(input.charAt(pos)))
				pos++;
		}
		return new BigDecimal(input.substring(start, pos));
	}

	private Object readLiteral(String lit, Object value) {
		if (!input.startsWith(lit, pos)) {
			throw new IllegalArgumentException("Expected '" + lit + "' at index " + pos);
		}
		pos += lit.length();
		return value;
	}

	private void expect(char c) {
		if (pos >= input.length() || input.charAt(pos) != c) {
			throw new IllegalArgumentException("Expected '" + c + "' at index " + pos);
		}
		pos++;
	}

	private boolean peek(char c) {
		return pos < input.length() && input.charAt(pos) == c;
	}

	private void skipWs() {
		while (pos < input.length()) {
			char c = input.charAt(pos);
			if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
				pos++;
			} else {
				break;
			}
		}
	}
}
