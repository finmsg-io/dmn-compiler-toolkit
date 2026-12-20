package io.finmsg.dmn.integration.kafkastreams;

import com.google.protobuf.ByteString;
import com.google.protobuf.Descriptors;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.Duration;
import com.google.protobuf.ListValue;
import com.google.protobuf.MessageOrBuilder;
import com.google.protobuf.Struct;
import com.google.protobuf.Timestamp;
import com.google.protobuf.Value;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Zero-new-dependency Protobuf {@link DmnRecordCodec} bridging arbitrary
 * {@link MessageOrBuilder} payloads (generated messages,
 * {@code DynamicMessage}, and {@link Struct}) into exact FEEL input bindings
 * for Kafka Streams 4.x (ADR-0022).
 *
 * <p>
 * Preserves exact integer/unsigned-64-bit precision via {@link BigDecimal},
 * converts {@link Timestamp} to UTC {@link java.time.OffsetDateTime} and
 * Protobuf {@link Duration} to {@link java.time.Duration}, preserves explicit
 * {@code NULL_VALUE} entries inside {@link Struct}, and rejects non-finite
 * {@code NaN}/{@code Infinity} floats with {@link DmnRecordCodecException}.
 */
public final class DmnProtobufRecordCodec<M extends MessageOrBuilder> implements DmnRecordCodec<M> {

	private static final String TIMESTAMP_FULL_NAME = Timestamp.getDescriptor().getFullName();
	private static final String DURATION_FULL_NAME = Duration.getDescriptor().getFullName();
	private static final String STRUCT_FULL_NAME = Struct.getDescriptor().getFullName();
	private static final String VALUE_FULL_NAME = Value.getDescriptor().getFullName();
	private static final String LIST_VALUE_FULL_NAME = ListValue.getDescriptor().getFullName();

	private final boolean useJsonFieldNames;

	private DmnProtobufRecordCodec(boolean useJsonFieldNames) {
		this.useJsonFieldNames = useJsonFieldNames;
	}

	/**
	 * Creates a codec using Protobuf schema field names (e.g.
	 * {@code payment_amount}).
	 */
	public static <M extends MessageOrBuilder> DmnProtobufRecordCodec<M> forProtoFieldNames() {
		return new DmnProtobufRecordCodec<>(false);
	}

	/**
	 * Creates a codec using Protobuf JSON camelCase field names (e.g.
	 * {@code paymentAmount}).
	 */
	public static <M extends MessageOrBuilder> DmnProtobufRecordCodec<M> forJsonFieldNames() {
		return new DmnProtobufRecordCodec<>(true);
	}

	@Override
	public Map<String, Object> decodeInputs(M message) throws DmnRecordCodecException {
		if (message == null) {
			throw new DmnRecordCodecException("Expected non-null Protobuf message", "$");
		}
		if (message instanceof Struct struct) {
			return decodeStruct(struct, "");
		}
		if (STRUCT_FULL_NAME.equals(message.getDescriptorForType().getFullName())) {
			return decodeDynamicStruct(message, "");
		}
		return decodeMessage(message, "");
	}

	private Map<String, Object> decodeMessage(MessageOrBuilder message, String path) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (FieldDescriptor field : message.getDescriptorForType().getFields()) {
			String name = useJsonFieldNames ? field.getJsonName() : field.getName();
			String childPath = path.isEmpty() ? name : path + "." + name;
			if (field.isMapField()) {
				List<?> entries = (List<?>) message.getField(field);
				if (!entries.isEmpty()) {
					out.put(name, decodeMapField(entries, childPath));
				}
			} else if (field.isRepeated()) {
				List<?> rawList = (List<?>) message.getField(field);
				if (!rawList.isEmpty()) {
					List<Object> converted = new ArrayList<>(rawList.size());
					for (int i = 0; i < rawList.size(); i++) {
						converted.add(convertFieldValue(field, rawList.get(i), childPath + "[" + i + "]"));
					}
					out.put(name, converted);
				}
			} else if (!field.hasPresence() || message.hasField(field)) {
				out.put(name, convertFieldValue(field, message.getField(field), childPath));
			}
		}
		return out;
	}

	private Map<String, Object> decodeMapField(List<?> entries, String path) {
		Map<String, Object> map = new LinkedHashMap<>();
		for (Object obj : entries) {
			MessageOrBuilder entryMsg = (MessageOrBuilder) obj;
			Descriptors.Descriptor desc = entryMsg.getDescriptorForType();
			FieldDescriptor keyField = desc.findFieldByName("key");
			FieldDescriptor valField = desc.findFieldByName("value");
			String key = String.valueOf(entryMsg.getField(keyField));
			map.put(key, convertFieldValue(valField, entryMsg.getField(valField), path + "." + key));
		}
		return map;
	}

	private Object convertFieldValue(FieldDescriptor field, Object raw, String path) {
		return switch (field.getType()) {
			case INT32, SINT32, SFIXED32 -> BigDecimal.valueOf(((Number) raw).intValue());
			case UINT32, FIXED32 -> BigDecimal.valueOf(Integer.toUnsignedLong(((Number) raw).intValue()));
			case INT64, SINT64, SFIXED64 -> BigDecimal.valueOf(((Number) raw).longValue());
			case UINT64, FIXED64 -> new BigDecimal(Long.toUnsignedString(((Number) raw).longValue()));
			case FLOAT -> {
				float f = ((Number) raw).floatValue();
				if (!Float.isFinite(f)) {
					throw new DmnRecordCodecException("Non-finite float value '" + f + "' at '" + path + "'", path);
				}
				yield new BigDecimal(Float.toString(f));
			}
			case DOUBLE -> {
				double d = ((Number) raw).doubleValue();
				if (!Double.isFinite(d)) {
					throw new DmnRecordCodecException("Non-finite double value '" + d + "' at '" + path + "'", path);
				}
				yield BigDecimal.valueOf(d);
			}
			case BOOL -> (Boolean) raw;
			case STRING -> (String) raw;
			case BYTES -> Base64.getEncoder().encodeToString(((ByteString) raw).toByteArray());
			case ENUM -> ((Descriptors.EnumValueDescriptor) raw).getName();
			case MESSAGE, GROUP -> convertNestedMessage((MessageOrBuilder) raw, path);
		};
	}

	private Object convertNestedMessage(MessageOrBuilder nested, String path) {
		String fullName = nested.getDescriptorForType().getFullName();
		if (TIMESTAMP_FULL_NAME.equals(fullName)) {
			if (nested instanceof Timestamp ts) {
				return Instant.ofEpochSecond(ts.getSeconds(), ts.getNanos()).atOffset(ZoneOffset.UTC);
			}
			long seconds = readLongField(nested, "seconds");
			int nanos = (int) readLongField(nested, "nanos");
			return Instant.ofEpochSecond(seconds, nanos).atOffset(ZoneOffset.UTC);
		}
		if (DURATION_FULL_NAME.equals(fullName)) {
			if (nested instanceof Duration dur) {
				return java.time.Duration.ofSeconds(dur.getSeconds(), dur.getNanos());
			}
			long seconds = readLongField(nested, "seconds");
			int nanos = (int) readLongField(nested, "nanos");
			return java.time.Duration.ofSeconds(seconds, nanos);
		}
		if (STRUCT_FULL_NAME.equals(fullName)) {
			return nested instanceof Struct s ? decodeStruct(s, path) : decodeDynamicStruct(nested, path);
		}
		if (VALUE_FULL_NAME.equals(fullName)) {
			return nested instanceof Value v ? decodeStructValue(v, path) : decodeDynamicValue(nested, path);
		}
		if (LIST_VALUE_FULL_NAME.equals(fullName)) {
			return nested instanceof ListValue lv ? decodeListValue(lv, path) : decodeDynamicListValue(nested, path);
		}
		return decodeMessage(nested, path);
	}

	private Map<String, Object> decodeStruct(Struct struct, String path) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (var entry : struct.getFieldsMap().entrySet()) {
			String key = entry.getKey();
			String childPath = path.isEmpty() ? key : path + "." + key;
			out.put(key, decodeStructValue(entry.getValue(), childPath));
		}
		return out;
	}

	private Map<String, Object> decodeDynamicStruct(MessageOrBuilder structMsg, String path) {
		FieldDescriptor fieldsDesc = structMsg.getDescriptorForType().findFieldByName("fields");
		if (fieldsDesc == null) {
			return Map.of();
		}
		return decodeMapField((List<?>) structMsg.getField(fieldsDesc), path);
	}

	private Object decodeDynamicValue(MessageOrBuilder valueMsg, String path) {
		Descriptors.OneofDescriptor kindOneof = valueMsg.getDescriptorForType().getOneofs().stream()
				.filter(o -> "kind".equals(o.getName())).findFirst().orElse(null);
		FieldDescriptor active = kindOneof != null ? valueMsg.getOneofFieldDescriptor(kindOneof) : null;
		if (active == null) {
			return null;
		}
		return switch (active.getName()) {
			case "null_value" -> null;
			case "bool_value" -> (Boolean) valueMsg.getField(active);
			case "string_value" -> (String) valueMsg.getField(active);
			case "number_value" -> {
				double d = ((Number) valueMsg.getField(active)).doubleValue();
				if (!Double.isFinite(d)) {
					throw new DmnRecordCodecException("Non-finite Struct number '" + d + "' at '" + path + "'", path);
				}
				yield BigDecimal.valueOf(d);
			}
			case "list_value" -> decodeDynamicListValue((MessageOrBuilder) valueMsg.getField(active), path);
			case "struct_value" -> {
				Map<String, Object> nested = decodeDynamicStruct((MessageOrBuilder) valueMsg.getField(active), path);
				if (nested.containsKey(DmnLosslessJsonCodec.TYPE_KEY)) {
					yield DmnLosslessJsonCodec.decodeAny(DmnLosslessJsonCodec.encode(nested));
				}
				yield nested;
			}
			default -> null;
		};
	}

	private List<Object> decodeDynamicListValue(MessageOrBuilder listMsg, String path) {
		FieldDescriptor valuesDesc = listMsg.getDescriptorForType().findFieldByName("values");
		if (valuesDesc == null) {
			return List.of();
		}
		List<?> raw = (List<?>) listMsg.getField(valuesDesc);
		List<Object> out = new ArrayList<>(raw.size());
		for (int i = 0; i < raw.size(); i++) {
			out.add(decodeDynamicValue((MessageOrBuilder) raw.get(i), path + "[" + i + "]"));
		}
		return out;
	}

	private Object decodeStructValue(Value value, String path) {
		return switch (value.getKindCase()) {
			case NULL_VALUE, KIND_NOT_SET -> null;
			case BOOL_VALUE -> value.getBoolValue();
			case STRING_VALUE -> value.getStringValue();
			case NUMBER_VALUE -> {
				double d = value.getNumberValue();
				if (!Double.isFinite(d)) {
					throw new DmnRecordCodecException("Non-finite Struct number '" + d + "' at '" + path + "'", path);
				}
				yield BigDecimal.valueOf(d);
			}
			case LIST_VALUE -> decodeListValue(value.getListValue(), path);
			case STRUCT_VALUE -> {
				Struct nested = value.getStructValue();
				if (nested.containsFields(DmnLosslessJsonCodec.TYPE_KEY)) {
					yield DmnLosslessJsonCodec.decodeAny(DmnLosslessJsonCodec.encode(decodeStruct(nested, path)));
				}
				yield decodeStruct(nested, path);
			}
		};
	}

	private List<Object> decodeListValue(ListValue listValue, String path) {
		List<Object> out = new ArrayList<>(listValue.getValuesCount());
		for (int i = 0; i < listValue.getValuesCount(); i++) {
			out.add(decodeStructValue(listValue.getValues(i), path + "[" + i + "]"));
		}
		return out;
	}

	private static long readLongField(MessageOrBuilder msg, String fieldName) {
		FieldDescriptor fd = Objects.requireNonNull(msg.getDescriptorForType().findFieldByName(fieldName));
		return ((Number) msg.getField(fd)).longValue();
	}
}
