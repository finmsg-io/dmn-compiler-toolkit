package io.finmsg.dmn.integration.kafkastreams;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.avro.LogicalType;
import org.apache.avro.LogicalTypes;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericFixed;
import org.apache.avro.generic.IndexedRecord;

/**
 * Lossless {@link DmnRecordCodec} for Apache Avro {@link IndexedRecord} values
 * ({@code GenericRecord} and generated {@code SpecificRecord}, compatible with
 * Schema Registry Kafka Streams serdes).
 *
 * <p>
 * Converts Avro {@code logicalType: decimal} ({@code bytes} and {@code fixed})
 * directly into exact {@link BigDecimal} values without IEEE-754 {@code double}
 * rounding, preserves explicit {@code null} fields, maps Avro temporal logical
 * types ({@code date}, {@code time-millis}, {@code time-micros},
 * {@code timestamp-millis}, {@code timestamp-micros},
 * {@code local-timestamp-millis}, {@code local-timestamp-micros}) to standard
 * {@code java.time} FEEL runtime types, and rejects non-finite {@code NaN} or
 * {@code Infinity} floats/doubles with a field-scoped
 * {@link DmnRecordCodecException}.
 */
public final class DmnAvroRecordCodec implements DmnRecordCodec<IndexedRecord> {

	private static final DmnAvroRecordCodec INSTANCE = new DmnAvroRecordCodec();

	private DmnAvroRecordCodec() {
	}

	/**
	 * Returns the stateless, thread-safe singleton {@link DmnAvroRecordCodec}.
	 */
	public static DmnAvroRecordCodec instance() {
		return INSTANCE;
	}

	@Override
	public Map<String, Object> decodeInputs(IndexedRecord record) throws DmnRecordCodecException {
		if (record == null) {
			throw new DmnRecordCodecException("Avro record must not be null", null);
		}
		Schema schema = record.getSchema();
		if (schema == null || schema.getType() != Schema.Type.RECORD) {
			throw new DmnRecordCodecException("Expected Avro RECORD schema", null);
		}
		return decodeRecord(record, schema, "");
	}

	private static Map<String, Object> decodeRecord(IndexedRecord record, Schema schema, String prefix) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (Schema.Field field : schema.getFields()) {
			String fieldName = field.name();
			String path = prefix.isEmpty() ? fieldName : prefix + "." + fieldName;
			Object raw = record.get(field.pos());
			out.put(fieldName, decodeValue(raw, field.schema(), path));
		}
		return out;
	}

	private static Object decodeValue(Object raw, Schema schema, String path) {
		if (raw == null) {
			return null;
		}
		Schema effective = unwrapUnion(raw, schema);
		LogicalType logicalType = effective.getLogicalType();

		if (logicalType instanceof LogicalTypes.Decimal decimalType) {
			return decodeDecimal(raw, decimalType, path);
		}
		if (logicalType instanceof LogicalTypes.Date) {
			if (raw instanceof LocalDate ld) {
				return ld;
			}
			if (raw instanceof Number n) {
				return LocalDate.ofEpochDay(n.longValue());
			}
			throw new DmnRecordCodecException("Invalid Avro date value: " + raw.getClass().getName(), path);
		}
		if (logicalType instanceof LogicalTypes.TimeMillis) {
			if (raw instanceof LocalTime lt) {
				return lt;
			}
			if (raw instanceof Number n) {
				return LocalTime.ofNanoOfDay(n.longValue() * 1_000_000L);
			}
			throw new DmnRecordCodecException("Invalid Avro time-millis value: " + raw.getClass().getName(), path);
		}
		if (logicalType instanceof LogicalTypes.TimeMicros) {
			if (raw instanceof LocalTime lt) {
				return lt;
			}
			if (raw instanceof Number n) {
				return LocalTime.ofNanoOfDay(n.longValue() * 1_000L);
			}
			throw new DmnRecordCodecException("Invalid Avro time-micros value: " + raw.getClass().getName(), path);
		}
		if (logicalType instanceof LogicalTypes.TimestampMillis) {
			if (raw instanceof Instant inst) {
				return inst.atOffset(ZoneOffset.UTC);
			}
			if (raw instanceof Number n) {
				return Instant.ofEpochMilli(n.longValue()).atOffset(ZoneOffset.UTC);
			}
			throw new DmnRecordCodecException("Invalid Avro timestamp-millis value: " + raw.getClass().getName(), path);
		}
		if (logicalType instanceof LogicalTypes.TimestampMicros) {
			if (raw instanceof Instant inst) {
				return inst.atOffset(ZoneOffset.UTC);
			}
			if (raw instanceof Number n) {
				long micros = n.longValue();
				long seconds = Math.floorDiv(micros, 1_000_000L);
				long nanoAdjustment = Math.floorMod(micros, 1_000_000L) * 1_000L;
				return Instant.ofEpochSecond(seconds, nanoAdjustment).atOffset(ZoneOffset.UTC);
			}
			throw new DmnRecordCodecException("Invalid Avro timestamp-micros value: " + raw.getClass().getName(), path);
		}
		if (logicalType instanceof LogicalTypes.LocalTimestampMillis) {
			if (raw instanceof LocalDateTime ldt) {
				return ldt;
			}
			if (raw instanceof Number n) {
				return LocalDateTime.ofInstant(Instant.ofEpochMilli(n.longValue()), ZoneOffset.UTC);
			}
			throw new DmnRecordCodecException("Invalid Avro local-timestamp-millis value: " + raw.getClass().getName(),
					path);
		}
		if (logicalType instanceof LogicalTypes.LocalTimestampMicros) {
			if (raw instanceof LocalDateTime ldt) {
				return ldt;
			}
			if (raw instanceof Number n) {
				long micros = n.longValue();
				long seconds = Math.floorDiv(micros, 1_000_000L);
				long nanoAdjustment = Math.floorMod(micros, 1_000_000L) * 1_000L;
				return LocalDateTime.ofInstant(Instant.ofEpochSecond(seconds, nanoAdjustment), ZoneOffset.UTC);
			}
			throw new DmnRecordCodecException("Invalid Avro local-timestamp-micros value: " + raw.getClass().getName(),
					path);
		}

		return switch (effective.getType()) {
			case NULL -> null;
			case BOOLEAN -> {
				if (raw instanceof Boolean b) {
					yield b;
				}
				throw new DmnRecordCodecException("Expected boolean at " + path, path);
			}
			case INT, LONG -> BigDecimal.valueOf(((Number) raw).longValue());
			case FLOAT -> {
				float f = ((Number) raw).floatValue();
				if (!Float.isFinite(f)) {
					throw new DmnRecordCodecException("Non-finite float value is not permitted in DMN", path);
				}
				yield new BigDecimal(Float.toString(f));
			}
			case DOUBLE -> {
				double d = ((Number) raw).doubleValue();
				if (!Double.isFinite(d)) {
					throw new DmnRecordCodecException("Non-finite double value is not permitted in DMN", path);
				}
				yield new BigDecimal(Double.toString(d));
			}
			case STRING, ENUM -> raw.toString();
			case BYTES -> {
				byte[] bytes = extractBytes(raw, path);
				yield Base64.getEncoder().encodeToString(bytes);
			}
			case FIXED -> {
				byte[] bytes = extractBytes(raw, path);
				yield Base64.getEncoder().encodeToString(bytes);
			}
			case RECORD -> {
				if (raw instanceof IndexedRecord nested) {
					yield decodeRecord(nested, effective, path);
				}
				throw new DmnRecordCodecException("Expected IndexedRecord at " + path, path);
			}
			case ARRAY -> {
				if (!(raw instanceof Collection<?> col)) {
					throw new DmnRecordCodecException("Expected Collection for Avro array at " + path, path);
				}
				List<Object> list = new ArrayList<>(col.size());
				Schema elemSchema = effective.getElementType();
				int idx = 0;
				for (Object elem : col) {
					list.add(decodeValue(elem, elemSchema, path + "[" + idx + "]"));
					idx++;
				}
				yield list;
			}
			case MAP -> {
				if (!(raw instanceof Map<?, ?> map)) {
					throw new DmnRecordCodecException("Expected Map for Avro map at " + path, path);
				}
				Map<String, Object> out = new LinkedHashMap<>();
				Schema valSchema = effective.getValueType();
				for (Map.Entry<?, ?> entry : map.entrySet()) {
					String key = String.valueOf(entry.getKey());
					out.put(key, decodeValue(entry.getValue(), valSchema, path + "." + key));
				}
				yield out;
			}
			case UNION -> throw new DmnRecordCodecException("Unexpected nested union at " + path, path);
		};
	}

	private static BigDecimal decodeDecimal(Object raw, LogicalTypes.Decimal decimalType, String path) {
		if (raw instanceof BigDecimal bd) {
			return bd;
		}
		byte[] unscaledBytes = extractBytes(raw, path);
		if (unscaledBytes.length == 0) {
			throw new DmnRecordCodecException("Empty byte sequence for Avro decimal", path);
		}
		return new BigDecimal(new BigInteger(unscaledBytes), decimalType.getScale());
	}

	private static byte[] extractBytes(Object raw, String path) {
		if (raw instanceof ByteBuffer buf) {
			ByteBuffer dup = buf.duplicate();
			byte[] bytes = new byte[dup.remaining()];
			dup.get(bytes);
			return bytes;
		}
		if (raw instanceof GenericFixed fixed) {
			return fixed.bytes().clone();
		}
		if (raw instanceof byte[] arr) {
			return arr;
		}
		throw new DmnRecordCodecException(
				"Expected ByteBuffer, GenericFixed, or byte[] but got " + raw.getClass().getName(), path);
	}

	private static Schema unwrapUnion(Object raw, Schema schema) {
		if (schema.getType() != Schema.Type.UNION) {
			return schema;
		}
		List<Schema> nonNull = new ArrayList<>();
		for (Schema branch : schema.getTypes()) {
			if (branch.getType() != Schema.Type.NULL) {
				nonNull.add(branch);
			}
		}
		if (nonNull.size() == 1) {
			return nonNull.getFirst();
		}
		for (Schema branch : nonNull) {
			if (matchesBranch(raw, branch)) {
				return branch;
			}
		}
		return nonNull.isEmpty() ? schema : nonNull.getFirst();
	}

	private static boolean matchesBranch(Object raw, Schema branch) {
		return switch (branch.getType()) {
			case BOOLEAN -> raw instanceof Boolean;
			case INT -> raw instanceof Integer || raw instanceof LocalDate || raw instanceof LocalTime;
			case LONG -> raw instanceof Long || raw instanceof Instant || raw instanceof LocalDateTime
					|| raw instanceof LocalTime;
			case FLOAT -> raw instanceof Float;
			case DOUBLE -> raw instanceof Double;
			case STRING -> raw instanceof CharSequence;
			case ENUM -> (raw instanceof org.apache.avro.generic.GenericEnumSymbol<?> sym
					&& branch.getFullName().equals(sym.getSchema().getFullName()))
					|| (raw instanceof Enum<?> e && branch.getEnumSymbols().contains(e.name()));
			case BYTES -> raw instanceof ByteBuffer || raw instanceof byte[] || raw instanceof BigDecimal;
			case FIXED -> (raw instanceof GenericFixed gf && branch.getFullName().equals(gf.getSchema().getFullName()))
					|| raw instanceof BigDecimal;
			case RECORD -> raw instanceof IndexedRecord ir && branch.getFullName().equals(ir.getSchema().getFullName());
			case ARRAY -> raw instanceof Collection<?>;
			case MAP -> raw instanceof Map<?, ?>;
			default -> false;
		};
	}
}
