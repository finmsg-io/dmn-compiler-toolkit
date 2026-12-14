package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.diff.SimpleJsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Shared strict JSON fixture loader for {@code fixture/v1} and compatible
 * legacy bare-array datasets ({@code R16-12} / {@code R16-13}).
 *
 * <p>
 * Guarantees identical validation behavior across {@code dmnc} CLI and
 * {@code dmn-lsp} MCP tools: missing or non-object {@code inputs} are always
 * rejected with explicit {@code file}, {@code recordIndex}, and
 * {@code fieldPath} diagnostics instead of silently defaulting to {@code {}}.
 */
public final class DmnFixtureLoader {

	private static final Set<String> ALLOWED_ENVELOPE_KEYS = Set.of("schemaVersion", "description", "model", "cases");
	private static final Set<String> ALLOWED_CASE_KEYS = Set.of("id", "description", "inputs", "decisions", "expected",
			"expectedError", "tags", "provenance");

	private DmnFixtureLoader() {
	}

	public static DmnFixture load(Path file) throws IOException {
		Objects.requireNonNull(file, "file");
		String text = Files.readString(file, StandardCharsets.UTF_8);
		return parse(text, file.toString());
	}

	public static DmnFixture parse(String jsonText, String sourceLabel) {
		String file = sourceLabel == null || sourceLabel.isBlank() ? "<inline>" : sourceLabel;
		Object parsed;
		try {
			parsed = SimpleJsonParser.parse(jsonText);
		} catch (RuntimeException ex) {
			throw new DmnFixtureException(file, null, "$", "Invalid JSON syntax: " + ex.getMessage(), ex);
		}
		return fromParsedObject(parsed, file);
	}

	@SuppressWarnings("unchecked")
	public static DmnFixture fromParsedObject(Object parsed, String sourceLabel) {
		String file = sourceLabel == null || sourceLabel.isBlank() ? "<inline>" : sourceLabel;
		if (parsed instanceof List<?> rawList) {
			List<DmnFixture.FixtureCase> cases = parseCaseList(rawList, file, "");
			return new DmnFixture(DmnFixture.SCHEMA_V1, true, null, null, cases);
		}
		if (!(parsed instanceof Map<?, ?> rawRoot)) {
			throw new DmnFixtureException(file, null, "$",
					"Fixture root must be a fixture/v1 JSON object or a legacy JSON array of {id, inputs} cases");
		}
		for (Object keyObj : rawRoot.keySet()) {
			String key = String.valueOf(keyObj);
			if (!ALLOWED_ENVELOPE_KEYS.contains(key)) {
				throw new DmnFixtureException(file, null, "$." + key, "Unknown top-level fixture property '" + key
						+ "' (allowed: schemaVersion, description, model, cases)");
			}
		}
		Object svObj = rawRoot.get("schemaVersion");
		if (!(svObj instanceof String sv) || sv.isBlank()) {
			throw new DmnFixtureException(file, null, "$.schemaVersion",
					"Missing or non-string 'schemaVersion' (expected \"" + DmnFixture.SCHEMA_V1 + "\")");
		}
		if (!DmnFixture.SCHEMA_V1.equals(sv)) {
			throw new DmnFixtureException(file, null, "$.schemaVersion",
					"Unsupported fixture schemaVersion '" + sv + "' (supported: \"" + DmnFixture.SCHEMA_V1 + "\")");
		}
		String description = optionalString(rawRoot, "description", file, null, "$.description");
		String model = optionalString(rawRoot, "model", file, null, "$.model");
		Object casesObj = rawRoot.get("cases");
		if (!(casesObj instanceof List<?> rawList)) {
			throw new DmnFixtureException(file, null, "$.cases", "Required property 'cases' must be a JSON array");
		}
		List<DmnFixture.FixtureCase> cases = parseCaseList(rawList, file, "cases");
		return new DmnFixture(sv, false, description, model, cases);
	}

	@SuppressWarnings("unchecked")
	private static List<DmnFixture.FixtureCase> parseCaseList(List<?> rawList, String file, String prefix) {
		if (rawList.isEmpty()) {
			String path = prefix.isEmpty() ? "$" : "$." + prefix;
			throw new DmnFixtureException(file, null, path, "Fixture must contain at least one case");
		}
		List<DmnFixture.FixtureCase> cases = new ArrayList<>(rawList.size());
		Set<String> seenIds = new HashSet<>();
		for (int i = 0; i < rawList.size(); i++) {
			String itemPath = prefix.isEmpty() ? "$[" + i + "]" : "$." + prefix + "[" + i + "]";
			Object itemObj = rawList.get(i);
			if (!(itemObj instanceof Map<?, ?> entry)) {
				throw new DmnFixtureException(file, i, itemPath, "Case entry must be a JSON object");
			}
			for (Object keyObj : entry.keySet()) {
				String key = String.valueOf(keyObj);
				if (!ALLOWED_CASE_KEYS.contains(key)) {
					throw new DmnFixtureException(file, i, itemPath + "." + key, "Unknown case property '" + key + "'");
				}
			}
			Object idObj = entry.get("id");
			if (!(idObj instanceof String id) || id.isBlank()) {
				throw new DmnFixtureException(file, i, itemPath + ".id",
						"Required property 'id' must be a non-blank string");
			}
			if (!seenIds.add(id)) {
				throw new DmnFixtureException(file, i, itemPath + ".id", "Duplicate case id '" + id + "'");
			}
			if (!entry.containsKey("inputs")) {
				throw new DmnFixtureException(file, i, itemPath + ".inputs",
						"Required property 'inputs' is missing (must be a JSON object, never silently defaulted to {})");
			}
			Object inputsObj = entry.get("inputs");
			if (!(inputsObj instanceof Map<?, ?>)) {
				throw new DmnFixtureException(file, i, itemPath + ".inputs",
						"Required property 'inputs' must be a JSON object");
			}
			Map<String, Object> inputs;
			try {
				inputs = (Map<String, Object>) DmnValueCodec.decode(inputsObj, itemPath + ".inputs");
			} catch (IllegalArgumentException ex) {
				throw new DmnFixtureException(file, i, itemPath + ".inputs", ex.getMessage(), ex);
			}

			String desc = optionalString(entry, "description", file, i, itemPath + ".description");
			List<String> decisions = optionalStringList(entry, "decisions", file, i, itemPath + ".decisions");
			List<String> tags = optionalStringList(entry, "tags", file, i, itemPath + ".tags");
			String expectedError = optionalNonBlankString(entry, "expectedError", file, i, itemPath + ".expectedError");

			Map<String, Object> expected = null;
			if (entry.containsKey("expected") && entry.get("expected") != null) {
				Object expObj = entry.get("expected");
				if (!(expObj instanceof Map<?, ?>)) {
					throw new DmnFixtureException(file, i, itemPath + ".expected",
							"Property 'expected' must be a JSON object mapping decision names to expected values");
				}
				try {
					expected = (Map<String, Object>) DmnValueCodec.decode(expObj, itemPath + ".expected");
				} catch (IllegalArgumentException ex) {
					throw new DmnFixtureException(file, i, itemPath + ".expected", ex.getMessage(), ex);
				}
			}

			Map<String, Object> provenance = null;
			if (entry.containsKey("provenance") && entry.get("provenance") != null) {
				Object provObj = entry.get("provenance");
				if (!(provObj instanceof Map<?, ?> pm)) {
					throw new DmnFixtureException(file, i, itemPath + ".provenance",
							"Property 'provenance' must be a JSON object");
				}
				provenance = new LinkedHashMap<>();
				for (var pe : pm.entrySet()) {
					provenance.put(String.valueOf(pe.getKey()), pe.getValue());
				}
			}

			cases.add(
					new DmnFixture.FixtureCase(id, desc, inputs, decisions, expected, expectedError, tags, provenance));
		}
		return cases;
	}

	private static String optionalString(Map<?, ?> map, String key, String file, Integer rec, String path) {
		if (!map.containsKey(key) || map.get(key) == null) {
			return null;
		}
		Object v = map.get(key);
		if (!(v instanceof String s)) {
			throw new DmnFixtureException(file, rec, path, "Property '" + key + "' must be a string");
		}
		return s;
	}

	private static String optionalNonBlankString(Map<?, ?> map, String key, String file, Integer rec, String path) {
		String s = optionalString(map, key, file, rec, path);
		if (s != null && s.isBlank()) {
			throw new DmnFixtureException(file, rec, path, "Property '" + key + "' must not be blank");
		}
		return s;
	}

	private static List<String> optionalStringList(Map<?, ?> map, String key, String file, Integer rec, String path) {
		if (!map.containsKey(key) || map.get(key) == null) {
			return List.of();
		}
		Object v = map.get(key);
		if (!(v instanceof List<?> list)) {
			throw new DmnFixtureException(file, rec, path, "Property '" + key + "' must be a JSON array of strings");
		}
		List<String> out = new ArrayList<>(list.size());
		for (int i = 0; i < list.size(); i++) {
			Object elem = list.get(i);
			if (!(elem instanceof String s) || s.isBlank()) {
				throw new DmnFixtureException(file, rec, path + "[" + i + "]", "Element must be a non-blank string");
			}
			out.add(s);
		}
		return out;
	}
}
