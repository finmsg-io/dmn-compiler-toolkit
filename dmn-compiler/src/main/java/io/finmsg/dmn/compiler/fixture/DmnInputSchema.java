package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.ir.RuntimeField;
import io.finmsg.dmn.ir.RuntimeType;
import io.finmsg.dmn.ir.RuntimeTypeKind;
import java.math.BigDecimal;
import java.util.*;

/**
 * Compiler-derived input schema builder ({@code R16-16}).
 *
 * <p>
 * Derives nested record, list, scalar, and temporal form schemas directly from
 * {@link DmnCompiledModel#inputTypes()} so VS Code forms and CLI/MCP tools
 * never duplicate FEEL type semantics.
 */
public final class DmnInputSchema {

	public static final String SCHEMA_VERSION = "dmn.input-schema/1";

	private DmnInputSchema() {
	}

	/**
	 * Builds a JSON-serializable input schema for {@code model}. If
	 * {@code allowedInputNames} is non-empty, only those inputs are included.
	 */
	public static Map<String, Object> derive(DmnCompiledModel model, Set<String> allowedInputNames) {
		Objects.requireNonNull(model, "model");
		List<Map<String, Object>> fields = new ArrayList<>();
		for (var entry : model.inputTypes().entrySet()) {
			String name = entry.getKey();
			if (allowedInputNames != null && !allowedInputNames.isEmpty() && !allowedInputNames.contains(name)) {
				continue;
			}
			fields.add(describeField(name, entry.getValue(), 0));
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("schemaVersion", SCHEMA_VERSION);
		out.put("modelName", model.modelName());
		out.put("fields", fields);
		out.put("exampleInputs", buildExampleObject(fields));
		return out;
	}

	private static Map<String, Object> describeField(String name, RuntimeType type, int depth) {
		Map<String, Object> f = new LinkedHashMap<>();
		f.put("name", name);
		RuntimeTypeKind kind = type == null ? RuntimeTypeKind.ANY : type.kind();
		f.put("kind", kind.name());
		f.put("widget", widgetFor(kind));
		f.put("nullable", true);
		if (kind == RuntimeTypeKind.CONTEXT && type != null && !type.fieldLayout().isEmpty() && depth < 8) {
			List<Map<String, Object>> children = new ArrayList<>();
			for (RuntimeField rf : type.fieldLayout()) {
				children.add(describeField(rf.name(), rf.type(), depth + 1));
			}
			f.put("fields", children);
		} else if (kind == RuntimeTypeKind.LIST && type != null && type.elementType() != null && depth < 8) {
			f.put("element", describeField("item", type.elementType(), depth + 1));
		}
		f.put("defaultExample", exampleFor(kind, type, depth));
		return f;
	}

	private static String widgetFor(RuntimeTypeKind kind) {
		return switch (kind) {
			case NUMBER -> "decimal";
			case STRING -> "string";
			case BOOLEAN -> "boolean";
			case DATE -> "date";
			case TIME -> "time";
			case DATE_TIME -> "dateTime";
			case YEARS_MONTHS_DURATION, DAYS_TIME_DURATION -> "duration";
			case CONTEXT -> "object";
			case LIST -> "array";
			default -> "json";
		};
	}

	private static Object exampleFor(RuntimeTypeKind kind, RuntimeType type, int depth) {
		return switch (kind) {
			case NUMBER -> BigDecimal.valueOf(1000);
			case STRING -> "STANDARD";
			case BOOLEAN -> Boolean.FALSE;
			case DATE -> Map.of(DmnValueCodec.TYPE_KEY, "date", DmnValueCodec.VALUE_KEY, "2026-12-15");
			case TIME -> Map.of(DmnValueCodec.TYPE_KEY, "time", DmnValueCodec.VALUE_KEY, "12:00:00Z");
			case DATE_TIME ->
				Map.of(DmnValueCodec.TYPE_KEY, "dateTime", DmnValueCodec.VALUE_KEY, "2026-12-15T12:00:00Z");
			case YEARS_MONTHS_DURATION -> Map.of(DmnValueCodec.TYPE_KEY, "duration", DmnValueCodec.VALUE_KEY, "P1Y");
			case DAYS_TIME_DURATION -> Map.of(DmnValueCodec.TYPE_KEY, "duration", DmnValueCodec.VALUE_KEY, "PT1H");
			case CONTEXT -> {
				Map<String, Object> m = new LinkedHashMap<>();
				if (type != null && depth < 8) {
					for (RuntimeField rf : type.fieldLayout()) {
						m.put(rf.name(), exampleFor(rf.type().kind(), rf.type(), depth + 1));
					}
				}
				yield m;
			}
			case LIST -> List.of();
			default -> null;
		};
	}

	private static Map<String, Object> buildExampleObject(List<Map<String, Object>> fields) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (Map<String, Object> f : fields) {
			out.put(String.valueOf(f.get("name")), f.get("defaultExample"));
		}
		return out;
	}
}
