package io.finmsg.dmn.generator.duckdb;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.ir.RuntimeType;
import io.finmsg.dmn.ir.RuntimeTypeKind;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class DuckDbNativeCodecTest {
	private static final String DECIMAL = "DECIMAL(38,10)";
	private static final RuntimeType NUMBER = RuntimeType.scalar(RuntimeTypeKind.NUMBER);
	private static final RuntimeType NUMBERS = RuntimeType.element(RuntimeTypeKind.LIST, NUMBER);

	@Test
	void preservesScalarValuesInExecutableLiterals() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:duckdb:");
				var statement = connection.createStatement()) {
			for (Object value : List.of(true, false, new BigDecimal("12345678901234567890.1234567890"), 42,
					"O'Brien\\data", LocalDate.of(2026, 12, 23), LocalDateTime.of(2026, 12, 23, 12, 30),
					LocalDateTime.of(2026, 12, 23, 12, 30, 1, 123456000), LocalTime.of(12, 30),
					LocalTime.of(12, 30, 1, 123456000))) {
				try (var result = statement.executeQuery("SELECT " + literal(value, null))) {
					assertThat(result.next()).isTrue();
					if (value instanceof Number number) {
						assertThat(result.getBigDecimal(1)).isEqualByComparingTo(new BigDecimal(number.toString()));
					} else if (value instanceof LocalDate date) {
						assertThat(result.getDate(1).toLocalDate()).isEqualTo(date);
					} else if (value instanceof LocalDateTime dateTime) {
						assertThat(result.getTimestamp(1).toLocalDateTime()).isEqualTo(dateTime);
					} else if (value instanceof LocalTime time) {
						assertThat(LocalTime.parse(result.getString(1))).isEqualTo(time);
					} else {
						assertThat(result.getObject(1)).isEqualTo(value);
					}
				}
			}
		}
	}

	@Test
	void preservesTemporalValuesThatRequireTextRepresentation() throws Exception {
		var precise = LocalDateTime.of(2026, 12, 23, 12, 30, 1, 123456789);
		for (Object value : List.of(precise, precise.atOffset(ZoneOffset.ofHours(2)),
				precise.atZone(ZoneId.of("Europe/Warsaw")), precise.toLocalTime(),
				OffsetTime.of(12, 30, 0, 0, ZoneOffset.ofHours(2)), Duration.ofSeconds(90), Period.ofMonths(14))) {
			try (var connection = DriverManager.getConnection("jdbc:duckdb:");
					var statement = connection.createStatement();
					var result = statement.executeQuery("SELECT " + literal(value, null))) {
				assertThat(result.next()).isTrue();
				assertThat(result.getString(1)).isEqualTo(value.toString());
			}
		}
	}

	@Test
	void bindsTypedNullsListsAndContextsWithoutLosingTheirShape() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:duckdb:");
				var statement = connection.createStatement()) {
			var context = new LinkedHashMap<String, Object>();
			context.put("owner", "O'Brien");
			context.put("amounts", List.of(1, 2));
			String sql = "SELECT " + literal(null, NUMBER) + " IS NULL, " + "len(" + literal(List.of(), NUMBERS) + "), "
					+ "len(" + literal(7, NUMBERS) + "), " + "list_extract("
					+ literal(Arrays.asList(1, null, 3), NUMBERS) + ", 2) IS NULL, " + "CAST("
					+ literal(List.of(true, "text", 3), null) + " AS VARCHAR), " + "json_extract_string("
					+ literal(context, null) + ", '$.owner'), " + "CAST(" + literal(Map.of(), null) + " AS VARCHAR)";
			try (var result = statement.executeQuery(sql)) {
				assertThat(result.next()).isTrue();
				assertThat(result.getBoolean(1)).isTrue();
				assertThat(result.getInt(2)).isZero();
				assertThat(result.getInt(3)).isEqualTo(1);
				assertThat(result.getBoolean(4)).isTrue();
				assertThat(result.getString(5)).isEqualTo("[true,\"text\",3.0000000000]");
				assertThat(result.getString(6)).isEqualTo("O'Brien");
				assertThat(result.getString(7)).isEqualTo("{}");
			}
		}
	}

	private static String literal(Object value, RuntimeType type) {
		return DuckDbNativeCodec.toDuckDbLiteral(value, type, DECIMAL);
	}
}
