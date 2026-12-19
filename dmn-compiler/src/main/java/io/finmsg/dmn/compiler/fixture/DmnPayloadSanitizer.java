package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.diff.SimpleJsonParser;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Production payload sanitizer ({@code R16-19}): converts pasted production
 * JSON payloads into commit-safe {@code fixture/v1} suites by extracting
 * model-required inputs (when a model is provided), flagging IEEE-754 float
 * precision risks, and redacting PII fields and string patterns.
 */
public final class DmnPayloadSanitizer {

	private static final Set<String> PII_KEY_SUBSTRINGS = Set.of("email", "ssn", "iban", "accountnumber", "cardnumber",
			"creditcard", "phone", "mobile", "firstname", "lastname", "fullname", "customername", "address", "street",
			"taxid", "passport", "dob", "dateofbirth", "nationalid");

	private static final Pattern EMAIL_PATTERN = Pattern.compile("(?i)[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}");
	private static final Pattern IBAN_PATTERN = Pattern.compile("\\b[A-Z]{2}\\d{2}[A-Z0-9]{11,30}\\b");
	private static final Pattern CARD_PATTERN = Pattern.compile("\\b(?:\\d[ -]*?){13,19}\\b");

	public record SanitizeResult(Map<String, Object> fixtureV1, List<String> redactedPaths,
			List<String> floatPrecisionWarnings, List<String> droppedUnknownInputs) {
		public String toFixtureJson() {
			return DmnValueCodec.encodeJson(fixtureV1);
		}
	}

	private DmnPayloadSanitizer() {
	}

	public static SanitizeResult sanitizeJson(String rawPayloadJson, String caseId, DmnCompiledModel optionalModel) {
		Object parsed = SimpleJsonParser.parse(rawPayloadJson);
		if (!(parsed instanceof Map<?, ?> rawMap)) {
			throw new IllegalArgumentException("Production payload must be a JSON object");
		}
		return sanitizeMap(rawMap, caseId, optionalModel);
	}

	@SuppressWarnings("unchecked")
	public static SanitizeResult sanitizeMap(Map<?, ?> rawMap, String caseId, DmnCompiledModel optionalModel) {
		List<String> redactedPaths = new ArrayList<>();
		List<String> floatWarnings = new ArrayList<>();
		List<String> dropped = new ArrayList<>();

		Set<String> allowedInputs = optionalModel == null ? Set.of() : optionalModel.inputSlots().keySet();
		Map<String, Object> cleanInputs = new LinkedHashMap<>();
		for (var e : rawMap.entrySet()) {
			String key = String.valueOf(e.getKey());
			if (!allowedInputs.isEmpty() && !allowedInputs.contains(key)) {
				dropped.add(key);
				continue;
			}
			cleanInputs.put(key, sanitizeValue(key, e.getValue(), key, redactedPaths, floatWarnings));
		}

		String safeId = (caseId == null || caseId.isBlank()) ? "sanitized-case-1" : caseId.trim();
		Map<String, Object> caseObj = new LinkedHashMap<>();
		caseObj.put("id", safeId);
		caseObj.put("inputs", cleanInputs);
		caseObj.put("tags", List.of("sanitized"));
		caseObj.put("provenance", Map.of("source", "captured", "rationale",
				"Sanitized from production payload (PII redacted: " + redactedPaths.size() + ")"));

		Map<String, Object> fixture = new LinkedHashMap<>();
		fixture.put("schemaVersion", DmnFixture.SCHEMA_V1);
		fixture.put("description", "Sanitized commit-safe fixture");
		fixture.put("cases", List.of(caseObj));

		return new SanitizeResult(fixture, List.copyOf(redactedPaths), List.copyOf(floatWarnings),
				List.copyOf(dropped));
	}

	private static Object sanitizeValue(String key, Object value, String path, List<String> redactedPaths,
			List<String> floatWarnings) {
		if (value == null || value instanceof Boolean) {
			return value;
		}
		if (isPiiKey(key)) {
			redactedPaths.add(path);
			return placeholderForKey(key);
		}
		if (value instanceof BigDecimal bd) {
			BigDecimal stripped = bd.stripTrailingZeros();
			if (stripped.precision() > 15) {
				floatWarnings.add(path + ": " + bd.toPlainString()
						+ " exceeds IEEE-754 binary64 precision (>15 digits); encoded as exact $dmnType=decimal");
				return Map.of(DmnValueCodec.TYPE_KEY, "decimal", DmnValueCodec.VALUE_KEY, bd.toPlainString());
			}
			return bd;
		}
		if (value instanceof String s) {
			if (EMAIL_PATTERN.matcher(s).find()) {
				redactedPaths.add(path);
				return "[REDACTED_EMAIL]";
			}
			if (IBAN_PATTERN.matcher(s).find()) {
				redactedPaths.add(path);
				return "[REDACTED_IBAN]";
			}
			if (CARD_PATTERN.matcher(s).find()) {
				redactedPaths.add(path);
				return "[REDACTED_CARD]";
			}
			return s;
		}
		if (value instanceof List<?> list) {
			List<Object> out = new ArrayList<>(list.size());
			for (int i = 0; i < list.size(); i++) {
				out.add(sanitizeValue(key, list.get(i), path + "[" + i + "]", redactedPaths, floatWarnings));
			}
			return out;
		}
		if (value instanceof Map<?, ?> map) {
			Map<String, Object> out = new LinkedHashMap<>();
			for (var e : map.entrySet()) {
				String ck = String.valueOf(e.getKey());
				out.put(ck, sanitizeValue(ck, e.getValue(), path + "." + ck, redactedPaths, floatWarnings));
			}
			return out;
		}
		return value;
	}

	private static boolean isPiiKey(String key) {
		if (key == null) {
			return false;
		}
		String norm = key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
		for (String sub : PII_KEY_SUBSTRINGS) {
			if (norm.contains(sub)) {
				return true;
			}
		}
		return false;
	}

	private static String placeholderForKey(String key) {
		String norm = key.toLowerCase(Locale.ROOT);
		if (norm.contains("email")) {
			return "[REDACTED_EMAIL]";
		}
		if (norm.contains("iban")) {
			return "[REDACTED_IBAN]";
		}
		if (norm.contains("card")) {
			return "[REDACTED_CARD]";
		}
		return "[REDACTED_PII]";
	}
}
