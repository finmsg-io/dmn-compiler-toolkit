package io.finmsg.dmn.generator.flinksql;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lossless deterministic Base64 binary codec for FEEL runtime values
 * transported between Apache Flink SQL queries and hybrid
 * {@link FlinkSqlDecisionFunction} calls.
 */
public final class FlinkSqlFeelValueCodec {

	private static final byte TAG_NULL = 0;
	private static final byte TAG_BOOLEAN = 1;
	private static final byte TAG_DECIMAL = 2;
	private static final byte TAG_STRING = 3;
	private static final byte TAG_LOCAL_DATE = 4;
	private static final byte TAG_LOCAL_TIME = 5;
	private static final byte TAG_OFFSET_TIME = 6;
	private static final byte TAG_LOCAL_DATE_TIME = 7;
	private static final byte TAG_OFFSET_DATE_TIME = 8;
	private static final byte TAG_ZONED_DATE_TIME = 9;
	private static final byte TAG_PERIOD = 10;
	private static final byte TAG_DURATION = 11;
	private static final byte TAG_LIST = 12;
	private static final byte TAG_MAP = 13;
	private static final byte TAG_ERROR = 14;

	/**
	 * Sentinel representing a FEEL runtime evaluation error transported losslessly
	 * over SQL.
	 */
	public record EncodedError(String message) {
	}

	private FlinkSqlFeelValueCodec() {
	}

	public static String encodeValue(Object value) {
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(baos)) {
			writeValue(out, value);
		} catch (IOException ex) {
			throw new IllegalStateException("Failed to encode FEEL value", ex);
		}
		return Base64.getEncoder().encodeToString(baos.toByteArray());
	}

	public static Object decodeValue(String encoded) {
		if (encoded == null) {
			return null;
		}
		byte[] bytes = Base64.getDecoder().decode(encoded);
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
			return readValue(in);
		} catch (IOException ex) {
			throw new IllegalStateException("Failed to decode FEEL value", ex);
		}
	}

	public static String encodeSlotMap(Map<Integer, Object> slots) {
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(baos)) {
			out.writeInt(slots.size());
			for (Map.Entry<Integer, Object> entry : slots.entrySet()) {
				out.writeInt(entry.getKey());
				writeValue(out, entry.getValue());
			}
		} catch (IOException ex) {
			throw new IllegalStateException("Failed to encode FEEL slot map", ex);
		}
		return Base64.getEncoder().encodeToString(baos.toByteArray());
	}

	public static Map<Integer, Object> decodeSlotMap(String encoded) {
		byte[] bytes = Base64.getDecoder().decode(encoded);
		Map<Integer, Object> result = new LinkedHashMap<>();
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
			int size = in.readInt();
			for (int i = 0; i < size; i++) {
				int slot = in.readInt();
				Object val = readValue(in);
				result.put(slot, val);
			}
		} catch (IOException ex) {
			throw new IllegalStateException("Failed to decode FEEL slot map", ex);
		}
		return result;
	}

	private static void writeString(DataOutputStream out, String s) throws IOException {
		byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
		out.writeInt(utf8.length);
		out.write(utf8);
	}

	private static String readString(DataInputStream in) throws IOException {
		int len = in.readInt();
		byte[] utf8 = in.readNBytes(len);
		return new String(utf8, StandardCharsets.UTF_8);
	}

	private static void writeValue(DataOutputStream out, Object value) throws IOException {
		if (value == null) {
			out.writeByte(TAG_NULL);
		} else if (value instanceof Boolean b) {
			out.writeByte(TAG_BOOLEAN);
			out.writeBoolean(b);
		} else if (value instanceof BigDecimal bd) {
			out.writeByte(TAG_DECIMAL);
			writeString(out, bd.toString());
		} else if (value instanceof Number n) {
			out.writeByte(TAG_DECIMAL);
			writeString(out, new BigDecimal(n.toString()).toString());
		} else if (value instanceof String s) {
			out.writeByte(TAG_STRING);
			writeString(out, s);
		} else if (value instanceof LocalDate d) {
			out.writeByte(TAG_LOCAL_DATE);
			writeString(out, d.toString());
		} else if (value instanceof LocalTime t) {
			out.writeByte(TAG_LOCAL_TIME);
			writeString(out, t.toString());
		} else if (value instanceof OffsetTime ot) {
			out.writeByte(TAG_OFFSET_TIME);
			writeString(out, ot.toString());
		} else if (value instanceof LocalDateTime ldt) {
			out.writeByte(TAG_LOCAL_DATE_TIME);
			writeString(out, ldt.toString());
		} else if (value instanceof OffsetDateTime odt) {
			out.writeByte(TAG_OFFSET_DATE_TIME);
			writeString(out, odt.toString());
		} else if (value instanceof ZonedDateTime zdt) {
			out.writeByte(TAG_ZONED_DATE_TIME);
			writeString(out, zdt.toString());
		} else if (value instanceof Period p) {
			out.writeByte(TAG_PERIOD);
			writeString(out, p.toString());
		} else if (value instanceof Duration d) {
			out.writeByte(TAG_DURATION);
			writeString(out, d.toString());
		} else if (value instanceof List<?> list) {
			out.writeByte(TAG_LIST);
			out.writeInt(list.size());
			for (Object elem : list) {
				writeValue(out, elem);
			}
		} else if (value instanceof Map<?, ?> map) {
			out.writeByte(TAG_MAP);
			out.writeInt(map.size());
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				writeString(out, String.valueOf(entry.getKey()));
				writeValue(out, entry.getValue());
			}
		} else if (value instanceof EncodedError err) {
			out.writeByte(TAG_ERROR);
			writeString(out, err.message() == null ? "" : err.message());
		} else {
			out.writeByte(TAG_STRING);
			writeString(out, value.toString());
		}
	}

	private static Object readValue(DataInputStream in) throws IOException {
		byte tag = in.readByte();
		return switch (tag) {
			case TAG_NULL -> null;
			case TAG_BOOLEAN -> in.readBoolean();
			case TAG_DECIMAL -> new BigDecimal(readString(in));
			case TAG_STRING -> readString(in);
			case TAG_LOCAL_DATE -> LocalDate.parse(readString(in));
			case TAG_LOCAL_TIME -> LocalTime.parse(readString(in));
			case TAG_OFFSET_TIME -> OffsetTime.parse(readString(in));
			case TAG_LOCAL_DATE_TIME -> LocalDateTime.parse(readString(in));
			case TAG_OFFSET_DATE_TIME -> OffsetDateTime.parse(readString(in));
			case TAG_ZONED_DATE_TIME -> ZonedDateTime.parse(readString(in));
			case TAG_PERIOD -> Period.parse(readString(in));
			case TAG_DURATION -> Duration.parse(readString(in));
			case TAG_LIST -> {
				int size = in.readInt();
				List<Object> list = new ArrayList<>(size);
				for (int i = 0; i < size; i++) {
					list.add(readValue(in));
				}
				yield list;
			}
			case TAG_MAP -> {
				int size = in.readInt();
				Map<String, Object> map = new LinkedHashMap<>(size);
				for (int i = 0; i < size; i++) {
					String k = readString(in);
					Object v = readValue(in);
					map.put(k, v);
				}
				yield map;
			}
			case TAG_ERROR -> new EncodedError(readString(in));
			default -> throw new IOException("Unknown FEEL codec tag: " + tag);
		};
	}
}
