package io.finmsg.dmn.generator.kql;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.ir.RuntimeType;
import io.finmsg.dmn.ir.RuntimeTypeKind;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KqlNativeCodecAndConstantFolderTest {

	@Test
	void encodesAllFeelRuntimeTypesToExactKqlLiterals() {
		RuntimeType any = RuntimeType.scalar(RuntimeTypeKind.ANY);
		assertThat(KqlNativeCodec.toKqlLiteral(null, RuntimeType.scalar(RuntimeTypeKind.NUMBER)))
				.isEqualTo("decimal(null)");
		assertThat(KqlNativeCodec.toKqlLiteral(true, RuntimeType.scalar(RuntimeTypeKind.BOOLEAN))).isEqualTo("true");
		assertThat(KqlNativeCodec.toKqlLiteral(false, RuntimeType.scalar(RuntimeTypeKind.BOOLEAN))).isEqualTo("false");
		assertThat(KqlNativeCodec.toKqlLiteral(new BigDecimal("123.45"), RuntimeType.scalar(RuntimeTypeKind.NUMBER)))
				.isEqualTo("decimal(123.45)");
		assertThat(KqlNativeCodec.toKqlLiteral(42, RuntimeType.scalar(RuntimeTypeKind.NUMBER)))
				.isEqualTo("decimal(42)");
		assertThat(KqlNativeCodec.toKqlLiteral("abc", RuntimeType.scalar(RuntimeTypeKind.STRING))).isEqualTo("\"abc\"");
		assertThat(KqlNativeCodec.toKqlLiteral(LocalDate.of(2026, 12, 20), RuntimeType.scalar(RuntimeTypeKind.DATE)))
				.isEqualTo("datetime(2026-12-20)");
		assertThat(KqlNativeCodec.toKqlLiteral(LocalDateTime.of(2026, 12, 20, 10, 15, 30), any))
				.isEqualTo("datetime(2026-12-20T10:15:30)");
		assertThat(KqlNativeCodec.toKqlLiteral(OffsetDateTime.of(2026, 12, 20, 10, 15, 30, 0, ZoneOffset.UTC), any))
				.isEqualTo("datetime(2026-12-20T10:15:30Z)");
		assertThat(KqlNativeCodec.toKqlLiteral(ZonedDateTime.of(2026, 12, 20, 10, 15, 30, 0, ZoneOffset.UTC), any))
				.isEqualTo("datetime(2026-12-20T10:15:30Z)");
		assertThat(KqlNativeCodec.toKqlLiteral(LocalTime.of(10, 15, 30), any)).isEqualTo("\"10:15:30\"");
		assertThat(KqlNativeCodec.toKqlLiteral(OffsetTime.of(10, 15, 30, 0, ZoneOffset.UTC), any))
				.isEqualTo("\"10:15:30Z\"");
		assertThat(KqlNativeCodec.toKqlLiteral(Duration.ofDays(1).plusHours(2).plusMinutes(3).plusSeconds(4), any))
				.isEqualTo("totimespan(\"1.02:03:04\")");
		assertThat(KqlNativeCodec.toKqlLiteral(Duration.ofSeconds(-5).minusNanos(500_000_000), any))
				.isEqualTo("totimespan(\"-00:00:05.5\")");
		assertThat(KqlNativeCodec.toKqlLiteral(Period.of(1, 2, 0), any)).isEqualTo("\"P1Y2M\"");
		assertThat(KqlNativeCodec.toKqlLiteral(List.of(), any)).isEqualTo("dynamic([])");
		assertThat(KqlNativeCodec.toKqlLiteral(List.of(new BigDecimal("1"), new BigDecimal("2")), any))
				.isEqualTo("pack_array(decimal(1), decimal(2))");
		assertThat(KqlNativeCodec.toKqlLiteral(Map.of(), any)).isEqualTo("dynamic({})");
		assertThat(KqlNativeCodec.toKqlLiteral(Map.of("k", "v"), any)).isEqualTo("bag_pack(\"k\", \"v\")");
	}

	@Test
	void foldsInputFreeDecisionsAndLowersLoopsFiltersQuantifiersAndCalendarBuiltins() {
		String dsl = """
				model "kql_extended"
				namespace "https://finmsg.io/dmn/kql/extended"

				input Items: Any
				input N: number
				input EventDate: date

				decision ConstantFolded: number = 10 + 20 * 3

				decision Doubled: Any
				  requires Items
				  = for x in Items return x * 2

				decision Filtered: Any
				  requires Items
				  = Items[item > 5]

				decision FirstItem: Any
				  requires Items
				  = Items[1]

				decision AnyPositive: boolean
				  requires Items
				  = some x in Items satisfies x > 0

				decision AllPositive: boolean
				  requires Items
				  = every x in Items satisfies x > 0

				decision SortedDesc: Any
				  requires Items
				  = sort(Items, function(x, y) x > y)

				decision ListMutations: Any
				  requires Items, N
				  = insert before(remove(append(Items, N), 1), 1, N)

				decision SubItems: Any
				  requires Items
				  = sublist(Items, 1, 2)

				decision FlatItems: Any
				  requires Items
				  = flatten(Items)

				decision StatsMean: number
				  requires Items
				  = mean(Items)

				decision CalendarInfo: Any
				  requires EventDate
				  = {
				      doy: day of year(EventDate),
				      dow: day of week(EventDate),
				      moy: month of year(EventDate),
				      woy: week of year(EventDate)
				    }
				""";

		DmnSource src = new DmnSource(DmnSourceId.of("memory:///kql_extended.decision"),
				dsl.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult comp = new DmnCompiler().compile(src, new InMemoryDmnModelResolver(List.of()),
				DmnCompilerOptions.optimized());
		assertThat(comp.isSuccess()).as("Diagnostics: %s", comp.diagnostics()).isTrue();
		DmnCompiledModel compiled = comp.compiledModel().orElseThrow();

		Map<Integer, String> slots = new LinkedHashMap<>();
		compiled.inputSlots().forEach((name, slot) -> slots.put(slot, name));
		compiled.decisionSlots().forEach((name, slot) -> slots.put(slot, name));

		DmnKqlGenerator gen = new DmnKqlGenerator();
		DmnKqlGeneratorOptions opts = DmnKqlGeneratorOptions.tabularQuery("Events", slots);
		assertThat(gen.diagnoseUnsupportedReasons(compiled.optimizedModel(), opts)).isEmpty();

		String q = gen.generate(compiled.optimizedModel(), opts).tabularQuery();
		assertThat(q).contains("| extend ConstantFolded = decimal(70)").contains("mv-expand")
				.contains("array_sort_desc(Items)").contains("array_slice(Items")
				.contains("series_stats_dynamic(Items).avg").contains("dayofyear(todatetime(EventDate))")
				.contains("dayofweek(todatetime(EventDate))").contains("monthofyear(todatetime(EventDate))")
				.contains("week_of_year(todatetime(EventDate))");
	}
}
