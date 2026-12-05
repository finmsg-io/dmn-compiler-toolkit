package io.finmsg.dmn.generator.sparksql;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.InMemoryDmnModelResolver;
import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.spark.sql.Dataset;
import org.apache.spark.sql.Row;
import org.apache.spark.sql.SparkSession;
import org.apache.spark.storage.StorageLevel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Pure-CTE Spark SQL batch throughput microbenchmark (zero UDFs, Catalyst
 * Whole-Stage CodeGen over cached in-memory DataFrames using Spark's built-in
 * {@code noop} benchmark sink).
 */
class SparkSqlPureCteBatchThroughputTest {

	private static final String TRAFFIC_DRG_DMN = """
			<?xml version="1.0" encoding="UTF-8"?>
			<definitions xmlns="https://www.omg.org/spec/DMN/20191111/MODEL/"
			             id="def-traffic-bench"
			             name="Traffic Violation Batch DRG"
			             namespace="urn:finmsg:r14:spark-bench">
			  <inputData id="in-speed" name="Driver Speed">
			    <variable id="var-speed" name="Driver Speed" typeRef="number"/>
			  </inputData>
			  <inputData id="in-limit" name="Speed Limit">
			    <variable id="var-limit" name="Speed Limit" typeRef="number"/>
			  </inputData>
			  <decision id="dec-points" name="Violation Points">
			    <variable id="var-points" name="Violation Points" typeRef="number"/>
			    <informationRequirement id="ir-1"><requiredInput href="#in-speed"/></informationRequirement>
			    <informationRequirement id="ir-2"><requiredInput href="#in-limit"/></informationRequirement>
			    <decisionTable id="dt-points" hitPolicy="UNIQUE">
			      <input id="in-excess">
			        <inputExpression id="ie-excess" typeRef="number"><text>Driver Speed - Speed Limit</text></inputExpression>
			      </input>
			      <output id="out-points" name="Violation Points" typeRef="number"/>
			      <rule id="r1"><inputEntry id="ie1"><text>&lt;= 0</text></inputEntry><outputEntry id="oe1"><text>0</text></outputEntry></rule>
			      <rule id="r2"><inputEntry id="ie2"><text>(0..10]</text></inputEntry><outputEntry id="oe2"><text>1</text></outputEntry></rule>
			      <rule id="r3"><inputEntry id="ie3"><text>(10..20]</text></inputEntry><outputEntry id="oe3"><text>3</text></outputEntry></rule>
			      <rule id="r4"><inputEntry id="ie4"><text>(20..30]</text></inputEntry><outputEntry id="oe4"><text>5</text></outputEntry></rule>
			      <rule id="r5"><inputEntry id="ie5"><text>&gt; 30</text></inputEntry><outputEntry id="oe5"><text>7</text></outputEntry></rule>
			    </decisionTable>
			  </decision>
			  <decision id="dec-action" name="Enforcement Action">
			    <variable id="var-action" name="Enforcement Action" typeRef="string"/>
			    <informationRequirement id="ir-3"><requiredDecision href="#dec-points"/></informationRequirement>
			    <decisionTable id="dt-action" hitPolicy="UNIQUE">
			      <input id="in-pts">
			        <inputExpression id="ie-pts" typeRef="number"><text>Violation Points</text></inputExpression>
			      </input>
			      <output id="out-action" name="Enforcement Action" typeRef="string"/>
			      <rule id="a1"><inputEntry id="aie1"><text>0</text></inputEntry><outputEntry id="aoe1"><text>"NONE"</text></outputEntry></rule>
			      <rule id="a2"><inputEntry id="aie2"><text>[1..3]</text></inputEntry><outputEntry id="aoe2"><text>"FINE"</text></outputEntry></rule>
			      <rule id="a3"><inputEntry id="aie3"><text>5</text></inputEntry><outputEntry id="aoe3"><text>"COURT"</text></outputEntry></rule>
			      <rule id="a4"><inputEntry id="aie4"><text>&gt;= 7</text></inputEntry><outputEntry id="aoe4"><text>"SUSPEND"</text></outputEntry></rule>
			    </decisionTable>
			  </decision>
			</definitions>
			""";

	private static SparkSession spark;
	private static SparkSqlProcessingAccounting processing;
	private final DmnCompiler compiler = new DmnCompiler();
	private final DmnSparkSqlGenerator generator = new DmnSparkSqlGenerator();

	@BeforeAll
	static void setupSpark() {
		spark = SparkSession.builder().appName("R14-02-PureCteBatchThroughput").master("local[*]")
				.config("spark.ui.enabled", "false").config("spark.sql.shuffle.partitions", "8").getOrCreate();
		processing = SparkSqlProcessingAccounting.attach(spark);
	}

	@AfterAll
	static void tearDownSpark() throws java.util.concurrent.TimeoutException {
		if (spark != null) {
			try {
				processing.report(spark, "SparkSqlPureCteBatchThroughputTest");
			} finally {
				spark.stop();
			}
		}
	}

	private void measurePureCte(String label, String sql, long rowCount, int warmupIters, int measuredIters) {
		// Warmup Catalyst codegen & HotSpot C2
		for (int w = 0; w < warmupIters; w++) {
			spark.sql(sql).write().format("noop").mode("overwrite").save();
		}
		long totalNs = 0L;
		for (int m = 0; m < measuredIters; m++) {
			long t0 = System.nanoTime();
			spark.sql(sql).write().format("noop").mode("overwrite").save();
			totalNs += (System.nanoTime() - t0);
		}
		double meanMs = (totalNs / (double) measuredIters) / 1_000_000.0;
		double rowsPerSec = rowCount / (meanMs / 1_000.0);
		double nsPerRow = (totalNs / (double) measuredIters) / rowCount;
		System.out.printf(Locale.ROOT, "| %-32s | %,10d | %8.2f ms | %,14.0f rows/s | %8.1f ns/row |%n", label,
				rowCount, meanMs, rowsPerSec, nsPerRow);
	}

	@Test
	void pureCteBatchThroughputTrafficAndAbigone() throws Exception {
		System.out.println("=== R14-02 Pure-CTE Spark 4.2.0 Batch Throughput (local[*], noop sink, 0 UDFs) ===");
		System.out.println("| Workload | Rows | Mean Batch | Throughput | Per-Row Cost |");
		System.out.println("| --- | ---: | ---: | ---: | ---: |");

		// 1. Traffic Violation 2-decision DRG (100k & 1M rows)
		DmnSource trafficSource = new DmnSource(DmnSourceId.of("urn:finmsg:r14:spark-bench"),
				TRAFFIC_DRG_DMN.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult trafficComp = compiler.compile(trafficSource, new InMemoryDmnModelResolver(List.of()),
				DmnCompilerOptions.optimized());
		assertThat(trafficComp.isSuccess()).isTrue();
		var trafficModel = trafficComp.compiledModel().orElseThrow();
		int speedSlot = trafficModel.inputSlots().get("Driver Speed");
		int limitSlot = trafficModel.inputSlots().get("Speed Limit");
		int actionSlot = trafficModel.decisionSlots().get("Enforcement Action");

		DmnSparkSqlGeneratorResult trafficGen = generator.generate(trafficComp.optimizedRuntimeModel().orElseThrow(),
				DmnSparkSqlGeneratorOptions.of("traffic_batch_input", false,
						Map.of(speedSlot, "driver_speed", limitSlot, "speed_limit")));
		String trafficSql = trafficGen.sqlFiles().get("Decision_" + actionSlot + ".sql");
		assertThat(trafficSql).contains("WITH _base_input AS").doesNotContain("dmn_eval_udf");

		for (long n : new long[]{100_000L, 1_000_000L}) {
			Dataset<Row> df = spark.range(0, n, 1, 8)
					.selectExpr("CAST(30 + (id % 5) * 10 + ((id * 17) % 55) - 10 AS DOUBLE) AS driver_speed",
							"CAST(30 + (id % 5) * 10 AS DOUBLE) AS speed_limit")
					.persist(StorageLevel.MEMORY_ONLY());
			df.count(); // materialize cache before timing
			df.createOrReplaceTempView("traffic_batch_input");
			measurePureCte("small-traffic-violation (2-dec)", trafficSql, n, 2, 3);
			df.unpersist();
		}

		// 2. Medium: Apache KIE abigone.dmn (21-decision DRG, 100k & 1M rows)
		Path abigonePath = Path.of("../dmn-benchmarks/src/main/resources/models/cross-provider/medium-abigone.dmn");
		if (Files.exists(abigonePath)) {
			DmnSource abigoneSource = new DmnSource(DmnSourceId.of(abigonePath.toUri().toString()),
					Files.readAllBytes(abigonePath));
			DmnCompilationResult abigoneComp = compiler.compile(abigoneSource, new InMemoryDmnModelResolver(List.of()),
					DmnCompilerOptions.optimized());
			assertThat(abigoneComp.isSuccess()).isTrue();
			var abigoneModel = abigoneComp.compiledModel().orElseThrow();
			RuntimeOptimizedModel abigoneOpt = abigoneComp.optimizedRuntimeModel().orElseThrow();

			Map<Integer, String> colMap = new LinkedHashMap<>();
			List<String> selectExprs = new java.util.ArrayList<>();
			int idx = 0;
			for (var entry : abigoneModel.inputSlots().entrySet()) {
				String col = "in_" + idx;
				colMap.put(entry.getValue(), col);
				selectExprs.add("((id >> " + idx + ") & 1) = 1 AS " + col);
				idx++;
			}
			int rootSlot = abigoneModel.decisionSlots().get("rootDecision");
			DmnSparkSqlGeneratorResult abigoneGen = generator.generate(abigoneOpt,
					DmnSparkSqlGeneratorOptions.of("abigone_batch_input", false, colMap));
			String abigoneSql = abigoneGen.sqlFiles().get("Decision_" + rootSlot + ".sql");
			assertThat(abigoneSql).contains("WITH _base_input AS").doesNotContain("dmn_eval_udf");

			for (long n : new long[]{100_000L, 1_000_000L}) {
				Dataset<Row> df = spark.range(0, n, 1, 8).selectExpr(selectExprs.toArray(String[]::new))
						.persist(StorageLevel.MEMORY_ONLY());
				df.count();
				df.createOrReplaceTempView("abigone_batch_input");
				measurePureCte("medium-abigone (21-dec DRG)", abigoneSql, n, 2, 3);
				df.unpersist();
			}
		}
		System.out.println("=== END SPARK PURE-CTE THROUGHPUT ===");
	}
}
