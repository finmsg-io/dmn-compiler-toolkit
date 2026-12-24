package io.finmsg.dmn.generator.kql;

import io.finmsg.dmn.ir.RuntimeType;
import io.finmsg.dmn.ir.RuntimeTypeKind;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Converts evaluated FEEL runtime values into exact, lossless Microsoft KQL
 * literal expressions for constant folding and {@code datatable(...)} test
 * harness input binding.
 */
public final class KqlNativeCodec {

	private KqlNativeCodec() {
	}

	/**
	 * Converts a runtime FEEL value into an exact KQL literal matching
	 * {@code targetType}.
	 */
	public static String toKqlLiteral(Object value, RuntimeType targetType) {
		if (value == null) {
			return KqlTypeMapper.nullLiteral(targetType);
		}
		if (value instanceof Boolean b) {
			return b ? "true" : "false";
		}
		if (value instanceof BigDecimal bd) {
			return "decimal(" + bd.toPlainString() + ")";
		}
		if (value instanceof Number n) {
			return "decimal(" + new BigDecimal(n.toString()).toPlainString() + ")";
		}
		if (value instanceof String s) {
			return KqlTypeMapper.stringLiteral(s);
		}
		if (value instanceof LocalDate d) {
			return "datetime(" + d.toString() + ")";
		}
		if (value instanceof LocalDateTime ldt) {
			return "datetime(" + ldt.toString() + ")";
		}
		if (value instanceof OffsetDateTime odt) {
			return "datetime(" + odt.toString() + ")";
		}
		if (value instanceof ZonedDateTime zdt) {
			return "datetime(" + zdt.toOffsetDateTime().toString() + ")";
		}
		if (value instanceof LocalTime lt) {
			return KqlTypeMapper.stringLiteral(lt.toString());
		}
		if (value instanceof OffsetTime ot) {
			return KqlTypeMapper.stringLiteral(ot.toString());
		}
		if (value instanceof Duration dur) {
			return formatDuration(dur);
		}
		if (value instanceof Period p) {
			return KqlTypeMapper.stringLiteral(p.toString());
		}
		if (value instanceof List<?> list) {
			if (list.isEmpty()) {
				return "dynamic([])";
			}
			StringJoiner sj = new StringJoiner(", ", "pack_array(", ")");
			RuntimeType elType = targetType != null && targetType.elementType() != null
					? targetType.elementType()
					: RuntimeType.scalar(RuntimeTypeKind.ANY);
			for (Object el : list) {
				sj.add(toKqlLiteral(el, elType));
			}
			return sj.toString();
		}
		if (value instanceof Map<?, ?> map) {
			if (map.isEmpty()) {
				return "dynamic({})";
			}
			StringJoiner sj = new StringJoiner(", ", "bag_pack(", ")");
			for (var entry : map.entrySet()) {
				sj.add(KqlTypeMapper.stringLiteral(String.valueOf(entry.getKey())));
				sj.add(toKqlLiteral(entry.getValue(), RuntimeType.scalar(RuntimeTypeKind.ANY)));
			}
			return sj.toString();
		}
		return KqlTypeMapper.stringLiteral(String.valueOf(value));
	}

	private static String formatDuration(Duration d) {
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
		return "totimespan(" + KqlTypeMapper.stringLiteral(sb.toString()) + ")";
	}
}
