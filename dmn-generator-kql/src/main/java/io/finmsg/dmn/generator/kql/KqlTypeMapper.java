package io.finmsg.dmn.generator.kql;

import io.finmsg.dmn.ir.RuntimeConstant;
import io.finmsg.dmn.ir.RuntimeType;
import io.finmsg.dmn.ir.RuntimeTypeKind;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Exact FEEL-to-KQL type mapping, identifier quoting, and literal formatting
 * per ADR-0029.
 */
public final class KqlTypeMapper {

	private static final Pattern BARE_IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");

	private static final Set<String> RESERVED_KEYWORDS = Set.of("and", "as", "asc", "between", "bool", "by", "case",
			"contains", "count", "datatable", "date", "datetime", "decimal", "desc", "distinct", "dynamic", "else",
			"endswith", "evaluate", "extend", "false", "fork", "from", "guid", "has", "iff", "iif", "in", "int",
			"isnull", "isnotnull", "join", "let", "limit", "long", "make-series", "matches", "mv-apply", "mv-expand",
			"not", "null", "of", "on", "or", "order", "pack", "parse", "print", "project", "project-away",
			"project-keep", "project-rename", "project-reorder", "range", "real", "regex", "render", "sample", "search",
			"serialize", "sort", "startswith", "string", "summarize", "take", "timespan", "to", "top", "true", "union",
			"where");

	private KqlTypeMapper() {
	}

	/** Maps a DMN Runtime IR type to its canonical Microsoft KQL column type. */
	public static String toKqlType(RuntimeType type) {
		if (type == null) {
			return "dynamic";
		}
		return switch (type.kind()) {
			case NUMBER -> "decimal";
			case STRING -> "string";
			case BOOLEAN -> "bool";
			case DATE, DATE_TIME -> "datetime";
			case DURATION, DAYS_TIME_DURATION -> "timespan";
			case TIME, YEARS_MONTHS_DURATION -> "string";
			case CONTEXT, LIST, RANGE, ANY, NULL, FUNCTION -> "dynamic";
		};
	}

	/** Returns the typed KQL {@code null} literal for {@code type}. */
	public static String nullLiteral(RuntimeType type) {
		return switch (toKqlType(type)) {
			case "decimal" -> "decimal(null)";
			case "bool" -> "bool(null)";
			case "datetime" -> "datetime(null)";
			case "timespan" -> "timespan(null)";
			case "string" -> "tostring(dynamic(null))";
			default -> "dynamic(null)";
		};
	}

	/** Wraps a KQL dynamic property expression in a typed KQL conversion. */
	public static String castDynamicTo(String expr, RuntimeType targetType) {
		if (targetType == null) {
			return expr;
		}
		return switch (toKqlType(targetType)) {
			case "decimal" -> "todecimal(" + expr + ")";
			case "string" -> "tostring(" + expr + ")";
			case "bool" -> "tobool(" + expr + ")";
			case "datetime" -> "todatetime(" + expr + ")";
			case "timespan" -> "totimespan(" + expr + ")";
			default -> expr;
		};
	}

	/**
	 * Quotes a KQL identifier using {@code ['...']} if it contains spaces,
	 * punctuation, or matches a reserved KQL keyword.
	 */
	public static String quoteIdentifier(String rawName) {
		if (rawName == null || rawName.isBlank()) {
			throw new IllegalArgumentException("KQL identifier must not be blank.");
		}
		if (BARE_IDENTIFIER.matcher(rawName).matches()
				&& !RESERVED_KEYWORDS.contains(rawName.toLowerCase(Locale.ROOT))) {
			return rawName;
		}
		return "['" + rawName.replace("\\", "\\\\").replace("'", "\\'") + "']";
	}

	/**
	 * Sanitizes an arbitrary model or decision name into a valid bare KQL function
	 * identifier.
	 */
	public static String sanitizeFunctionName(String rawName) {
		if (rawName == null || rawName.isBlank()) {
			return "EvaluateDmnModel";
		}
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < rawName.length(); i++) {
			char c = rawName.charAt(i);
			if (Character.isLetterOrDigit(c) || c == '_') {
				sb.append(c);
			} else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '_') {
				sb.append('_');
			}
		}
		String cleaned = sb.toString().replaceAll("^_+|_+$", "");
		if (cleaned.isEmpty() || Character.isDigit(cleaned.charAt(0))) {
			cleaned = "Dmn_" + cleaned;
		}
		if (RESERVED_KEYWORDS.contains(cleaned.toLowerCase(Locale.ROOT))) {
			cleaned = "Dmn_" + cleaned;
		}
		return cleaned;
	}

	/** Formats a Java string as an escaped KQL double-quoted string literal. */
	public static String stringLiteral(String value) {
		if (value == null) {
			return "tostring(dynamic(null))";
		}
		StringBuilder sb = new StringBuilder(value.length() + 2);
		sb.append('"');
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
				case '\\' -> sb.append("\\\\");
				case '"' -> sb.append("\\\"");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\t' -> sb.append("\\t");
				default -> sb.append(c);
			}
		}
		sb.append('"');
		return sb.toString();
	}

	/** Formats a typed {@link RuntimeConstant} as an exact KQL scalar literal. */
	public static String formatConstant(RuntimeConstant constant) {
		return switch (constant.kind()) {
			case NULL -> nullLiteral(constant.type());
			case BOOLEAN -> Boolean.parseBoolean(constant.value()) ? "true" : "false";
			case NUMBER -> {
				BigDecimal bd = new BigDecimal(constant.value());
				yield "decimal(" + bd.toPlainString() + ")";
			}
			case STRING -> stringLiteral(constant.value());
			case DATE, DATE_TIME -> "datetime(" + constant.value() + ")";
			case TIME -> stringLiteral(constant.value());
			case DURATION -> formatDurationLiteral(constant.value(), constant.type().kind());
		};
	}

	private static String formatDurationLiteral(String iso, RuntimeTypeKind kind) {
		if (kind == RuntimeTypeKind.YEARS_MONTHS_DURATION) {
			return stringLiteral(iso);
		}
		try {
			Duration d = Duration.parse(iso);
			boolean neg = d.isNegative();
			Duration abs = d.abs();
			long days = abs.toDays();
			long hours = abs.toHoursPart();
			long minutes = abs.toMinutesPart();
			long seconds = abs.toSecondsPart();
			int nanos = abs.toNanosPart();
			StringBuilder sb = new StringBuilder();
			if (neg) {
				sb.append('-');
			}
			if (days > 0) {
				sb.append(days).append('.');
			}
			sb.append(String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds));
			if (nanos > 0) {
				String frac = String.format(Locale.ROOT, "%09d", nanos).replaceAll("0+$", "");
				sb.append('.').append(frac);
			}
			return "totimespan(" + stringLiteral(sb.toString()) + ")";
		} catch (Exception e) {
			return "totimespan(" + stringLiteral(iso) + ")";
		}
	}
}
