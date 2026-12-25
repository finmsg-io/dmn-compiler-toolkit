package io.finmsg.dmn.generator.flinksql;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.FilesystemDmnModelResolver;
import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.flink.table.api.DataTypes;
import org.apache.flink.table.api.EnvironmentSettings;
import org.apache.flink.table.api.Table;
import org.apache.flink.table.api.TableEnvironment;
import org.apache.flink.types.Row;
import org.apache.flink.util.CloseableIterator;
import org.junit.jupiter.api.Test;

/**
 * End-to-end Apache Flink 2.2.1 Table API / SQL integration tests verifying
 * pure-CTE batch, append-only streaming enrichment, and hybrid lossless
 * ScalarFunction fallback execution.
 */
class DmnFlinkSqlGeneratorIntegrationTest {

	private static Path catalogDir() {
		Path candidate = Path.of("examples", "pattern-catalog");
		if (Files.isDirectory(candidate)) {
			return candidate;
		}
		return Path.of("..", "examples", "pattern-catalog").normalize();
	}

	private static Map<Integer, String> slotNames(DmnCompilationResult compiled) {
		Map<Integer, String> names = new LinkedHashMap<>();
		var model = compiled.compiledModel().orElseThrow();
		model.inputSlots().forEach((name, slot) -> names.put(slot, name));
		model.decisionSlots().forEach((name, slot) -> names.put(slot, name));
		return names;
	}

	private static List<Row> collect(TableEnvironment env, String sql) throws Exception {
		List<Row> rows = new ArrayList<>();
		try (CloseableIterator<Row> it = env.executeSql(sql).collect()) {
			while (it.hasNext()) {
				rows.add(it.next());
			}
		}
		return rows;
	}

	@Test
	void pureCteTieredFeeScheduleExecutesNativelyInFlinkBatchAndStreaming() throws Exception {
		Path dir = catalogDir();
		Path modelPath = dir.resolve("tiered-fee-schedule.decision");
		DmnSource source = new DmnSource(DmnSourceId.of(modelPath.toUri().toString()), Files.readAllBytes(modelPath));
		DmnCompilationResult compiled = new DmnCompiler().compile(source, new FilesystemDmnModelResolver(dir),
				DmnCompilerOptions.optimized());
		assertThat(compiled.hasErrors()).isFalse();

		DmnFlinkSqlGeneratorOptions opts = DmnFlinkSqlGeneratorOptions.streamingEnrichment("orders_in", "orders_out",
				List.of("msg_id"), slotNames(compiled));
		DmnFlinkSqlGeneratorResult generated = new DmnFlinkSqlGenerator()
				.generate(compiled.optimizedRuntimeModel().orElseThrow(), opts);

		assertThat(generated.allNative()).isTrue();
		assertThat(generated.functions()).isEmpty();
		assertThat(generated.schemaDdlSql()).contains("CREATE TABLE `orders_in`").contains("`msg_id` STRING");
		assertThat(generated.enrichmentJobSql()).startsWith("INSERT INTO `orders_out`");

		// Execute in BOTH Batch mode and Append-Only Streaming mode
		for (EnvironmentSettings settings : List.of(EnvironmentSettings.inBatchMode(),
				EnvironmentSettings.inStreamingMode())) {
			TableEnvironment env = TableEnvironment.create(settings);
			Table inputTable = env.fromValues(
					DataTypes.ROW(DataTypes.FIELD("msg_id", DataTypes.STRING()),
							DataTypes.FIELD("Amount", DataTypes.DECIMAL(38, 10)),
							DataTypes.FIELD("Segment", DataTypes.STRING())),
					Row.of("m1", new BigDecimal("2000000"), "INSTITUTIONAL"),
					Row.of("m2", new BigDecimal("100"), "RETAIL"), Row.of("m3", new BigDecimal("200000"), "CORPORATE"));
			env.createTemporaryView("orders_in", inputTable);

			List<Row> rows = collect(env, generated.allDecisionsSql());
			assertThat(rows).hasSize(3);
			Map<String, Row> byId = new LinkedHashMap<>();
			for (Row r : rows) {
				byId.put((String) r.getField("msg_id"), r);
			}
			assertThat(toDecimal(byId.get("m1").getField("FeeBps"))).isEqualByComparingTo("5");
			assertThat(toDecimal(byId.get("m1").getField("FinalFee"))).isEqualByComparingTo("1000");
			assertThat(toDecimal(byId.get("m2").getField("FeeBps"))).isEqualByComparingTo("50");
			assertThat(toDecimal(byId.get("m2").getField("FinalFee"))).isEqualByComparingTo("5");
			assertThat(toDecimal(byId.get("m3").getField("FeeBps"))).isEqualByComparingTo("15");
			assertThat(toDecimal(byId.get("m3").getField("FinalFee"))).isEqualByComparingTo("300");
		}
	}

	@Test
	void pureCteCreditRiskScorecardAndDateWindowExecuteNativelyInFlink() throws Exception {
		Path dir = catalogDir();

		// 1. Structured ROW + COLLECT SUM scorecard
		Path creditPath = dir.resolve("credit-risk-scoring.decision");
		DmnCompilationResult creditCompiled = new DmnCompiler().compile(
				new DmnSource(DmnSourceId.of(creditPath.toUri().toString()), Files.readAllBytes(creditPath)),
				new FilesystemDmnModelResolver(dir), DmnCompilerOptions.optimized());
		DmnFlinkSqlGeneratorResult creditGen = new DmnFlinkSqlGenerator().generate(
				creditCompiled.optimizedRuntimeModel().orElseThrow(),
				DmnFlinkSqlGeneratorOptions.pureCte("borrowers", slotNames(creditCompiled)));
		assertThat(creditGen.allNative()).isTrue();

		TableEnvironment env = TableEnvironment.create(EnvironmentSettings.inBatchMode());
		Table borrowers = env.fromValues(
				DataTypes.ROW(DataTypes.FIELD("Borrower",
						DataTypes.ROW(DataTypes.FIELD("CreditScore", DataTypes.DECIMAL(38, 10)),
								DataTypes.FIELD("DebtToIncomeRatio", DataTypes.DECIMAL(38, 10)),
								DataTypes.FIELD("EmploymentYears", DataTypes.DECIMAL(38, 10)),
								DataTypes.FIELD("Delinquencies", DataTypes.DECIMAL(38, 10))))),
				Row.of(Row.of(new BigDecimal("780"), new BigDecimal("0.22"), new BigDecimal("6"), BigDecimal.ZERO)),
				Row.of(Row.of(new BigDecimal("640"), new BigDecimal("0.50"), new BigDecimal("1"),
						new BigDecimal("3"))));
		env.createTemporaryView("borrowers", borrowers);

		List<Row> creditRows = collect(env, creditGen.allDecisionsSql());
		assertThat(creditRows).hasSize(2);
		assertThat((BigDecimal) creditRows.get(0).getField("ScorecardPoints")).isEqualByComparingTo("100");
		assertThat(creditRows.get(0).getField("RiskGrade")).isEqualTo("AAA");
		assertThat((BigDecimal) creditRows.get(1).getField("ScorecardPoints")).isEqualByComparingTo("-10");
		assertThat(creditRows.get(1).getField("RiskGrade")).isEqualTo("DECLINE");

		// 2. Date-window eligibility
		Path datePath = dir.resolve("date-window-eligibility.decision");
		DmnCompilationResult dateCompiled = new DmnCompiler().compile(
				new DmnSource(DmnSourceId.of(datePath.toUri().toString()), Files.readAllBytes(datePath)),
				new FilesystemDmnModelResolver(dir), DmnCompilerOptions.optimized());
		DmnFlinkSqlGeneratorResult dateGen = new DmnFlinkSqlGenerator().generate(
				dateCompiled.optimizedRuntimeModel().orElseThrow(),
				DmnFlinkSqlGeneratorOptions.pureCte("windows", slotNames(dateCompiled)));
		assertThat(dateGen.allNative()).isTrue();

		Table windows = env.fromValues(DataTypes.ROW(DataTypes.FIELD("RequestDate", DataTypes.DATE()),
				DataTypes.FIELD("WindowStart", DataTypes.DATE()), DataTypes.FIELD("WindowEnd", DataTypes.DATE())),
				Row.of(LocalDate.of(2026, 6, 15), LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30)),
				Row.of(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30)));
		env.createTemporaryView("windows", windows);

		List<Row> dateRows = collect(env, dateGen.allDecisionsSql());
		assertThat(dateRows.get(0).getField("EligibilityStatus")).isEqualTo("ELIGIBLE");
		assertThat(dateRows.get(1).getField("EligibilityStatus")).isEqualTo("OUTSIDE_WINDOW");
	}

	@Test
	void hybridFallbackExecutesFeelLoopsLosslesslyInFlink() throws Exception {
		String dsl = """
				model LoopModel
				namespace "urn:flink:loop"
				input N: number
				decision SquaresSum: number
				  requires N
				  = sum(for i in 1..N return i * i)
				""";
		DmnCompilationResult compiled = new DmnCompiler()
				.compile(new DmnSource(DmnSourceId.of("memory:loop.decision"), dsl.getBytes()));
		assertThat(compiled.hasErrors()).isFalse();

		DmnFlinkSqlGeneratorResult generated = new DmnFlinkSqlGenerator().generate(
				compiled.optimizedRuntimeModel().orElseThrow(),
				DmnFlinkSqlGeneratorOptions.hybrid("loop_in", slotNames(compiled), ExternalJavaPolicy.denyAll()));
		assertThat(generated.allNative()).isFalse();
		assertThat(generated.functions()).hasSize(1);

		TableEnvironment env = TableEnvironment.create(EnvironmentSettings.inBatchMode());
		generated.registerFunctions(env);

		int nSlot = compiled.compiledModel().orElseThrow().inputSlots().get("N");
		String encoded = FlinkSqlFeelValueCodec.encodeSlotMap(Map.of(nSlot, new BigDecimal("5")));
		Table in = env.fromValues(
				DataTypes.ROW(DataTypes.FIELD("N", DataTypes.DECIMAL(38, 10)),
						DataTypes.FIELD(DmnFlinkSqlGenerator.FALLBACK_PAYLOAD_COLUMN, DataTypes.STRING())),
				Row.of(new BigDecimal("5"), encoded));
		env.createTemporaryView("loop_in", in);

		List<Row> rows = collect(env, generated.allDecisionsSql());
		assertThat(rows).hasSize(1);
		Object decoded = FlinkSqlFeelValueCodec.decodeValue((String) rows.get(0).getField("SquaresSum"));
		assertThat((BigDecimal) decoded).isEqualByComparingTo("55"); // 1+4+9+16+25
	}

	@Test
	void literalForLoopPreservesOrderDuplicatesAndNullsWithParallelExecution() throws Exception {
		String dsl = """
				model OrderedLoop
				namespace "urn:flink:ordered-loop"
				type Numbers list<number>
				input Value: number
				decision Multiples: Numbers
				  requires Value
				  = for x in [2, 3, 4, 5] return x * Value
				decision WithNulls: Numbers
				  requires Value
				  = for x in [5, 2, 5, 3] return if x = 2 then null else x * Value
				""";
		DmnCompilationResult compiled = new DmnCompiler()
				.compile(new DmnSource(DmnSourceId.of("memory:ordered-loop.decision"), dsl.getBytes()));
		assertThat(compiled.hasErrors()).isFalse();
		var generated = new DmnFlinkSqlGenerator().generate(compiled.optimizedRuntimeModel().orElseThrow(),
				DmnFlinkSqlGeneratorOptions.pureCte("ordered_inputs", slotNames(compiled)));
		assertThat(generated.allNative()).isTrue();
		assertThat(generated.allDecisionsSql()).doesNotContain("ARRAY_AGG");
		TableEnvironment env = TableEnvironment.create(EnvironmentSettings.inBatchMode());
		env.getConfig().set("parallelism.default", "4");
		env.createTemporaryView("ordered_inputs",
				env.fromValues(DataTypes.ROW(DataTypes.FIELD("Value", DataTypes.DECIMAL(38, 10))),
						Row.of(new BigDecimal("10")), Row.of(new BigDecimal("-3")), Row.of(BigDecimal.ZERO)));
		List<Row> rows = collect(env, generated.allDecisionsSql());
		assertThat(rows).hasSize(3);
		for (Row row : rows) {
			BigDecimal value = (BigDecimal) row.getField("Value");
			Object[] multiples = (Object[]) row.getField("Multiples");
			assertThat(multiples).hasSize(4);
			for (int i = 0; i < multiples.length; i++) {
				assertThat((BigDecimal) multiples[i]).isEqualByComparingTo(value.multiply(BigDecimal.valueOf(i + 2)));
			}
			Object[] withNulls = (Object[]) row.getField("WithNulls");
			assertThat(withNulls).hasSize(4);
			assertThat((BigDecimal) withNulls[0]).isEqualByComparingTo(value.multiply(BigDecimal.valueOf(5)));
			assertThat(withNulls[1]).isNull();
			assertThat((BigDecimal) withNulls[2]).isEqualByComparingTo(value.multiply(BigDecimal.valueOf(5)));
			assertThat((BigDecimal) withNulls[3]).isEqualByComparingTo(value.multiply(BigDecimal.valueOf(3)));
		}
	}

	private static BigDecimal toDecimal(Object value) {
		if (value instanceof BigDecimal bd) {
			return bd;
		}
		if (value instanceof Number n) {
			return BigDecimal.valueOf(n.doubleValue());
		}
		return new BigDecimal(String.valueOf(value));
	}
}
