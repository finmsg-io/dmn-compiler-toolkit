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
import java.util.Arrays;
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

	private static String sparkMaster;

	@BeforeAll
	static void setupSpark() {
		String coresProp = System.getProperty("spark.bench.cores", "").trim();
		sparkMaster = coresProp.isEmpty() ? "local[*]" : "local[" + coresProp + "]";
		spark = SparkSession.builder().appName("R14-02-PureCteBatchThroughput").master(sparkMaster)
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

	private void measurePureCte(String label, String sql, long rowCount, int partitions, int warmupIters,
			int measuredIters, boolean dumpExplain) {
		// Verify physical plan has no unexpected Exchange shuffles and optionally dump
		// formatted/codegen plans
		Dataset<Row> planDf = spark.sql(sql);
		String formattedPlan = planDf.queryExecution().executedPlan().toString();
		assertThat(formattedPlan).as("Pure-CTE per-row evaluation should not introduce Exchange shuffles")
				.doesNotContain("Exchange ");
		if (dumpExplain) {
			System.out.println("--- EXPLAIN FORMATTED: " + label + " ---");
			planDf.explain("formatted");
			System.out.println("--- EXPLAIN CODEGEN: " + label + " ---");
			planDf.explain("codegen");
		}
		// Verify output rows are actually produced (deterministic row count parity)
		assertThat(planDf.count()).isEqualTo(rowCount);

		// Warmup Catalyst codegen & HotSpot C2
		for (int w = 0; w < warmupIters; w++) {
			spark.sql(sql).write().format("noop").mode("overwrite").save();
		}
		long[] planNs = new long[measuredIters];
		long[] execNs = new long[measuredIters];
		long[] totalNs = new long[measuredIters];
		for (int m = 0; m < measuredIters; m++) {
			long t0 = System.nanoTime();
			Dataset<Row> planned = spark.sql(sql);
			planned.queryExecution().executedPlan();
			long t1 = System.nanoTime();
			planned.write().format("noop").mode("overwrite").save();
			long t2 = System.nanoTime();
			planNs[m] = t1 - t0;
			execNs[m] = t2 - t1;
			totalNs[m] = t2 - t0;
		}
		Arrays.sort(planNs);
		Arrays.sort(execNs);
		Arrays.sort(totalNs);
		double medianPlanMs = planNs[measuredIters / 2] / 1_000_000.0;
		double medianExecMs = execNs[measuredIters / 2] / 1_000_000.0;
		double medianTotalMs = totalNs[measuredIters / 2] / 1_000_000.0;
		double minTotalMs = totalNs[0] / 1_000_000.0;
		double maxTotalMs = totalNs[measuredIters - 1] / 1_000_000.0;
		double rowsPerSec = rowCount / (medianExecMs / 1_000.0);
		double nsPerRow = execNs[measuredIters / 2] / (double) rowCount;
		System.out.printf(Locale.ROOT,
				"| %-32s | %2d | %,10d | %6.2f ms | %8.2f ms | %6.2f..%6.2f ms | %,14.0f rows/s | %8.1f ns/row |%n",
				label, partitions, rowCount, medianPlanMs, medianExecMs, minTotalMs, maxTotalMs, rowsPerSec, nsPerRow);
	}

	private static int[] parsePartitions() {
		String prop = System.getProperty("spark.bench.partitions", "8").trim();
		String[] parts = prop.split(",");
		int[] out = new int[parts.length];
		for (int i = 0; i < parts.length; i++) {
			out[i] = Integer.parseInt(parts[i].trim());
		}
		return out;
	}

	@Test
	void pureCteBatchThroughputTrafficAndAbigone() throws Exception {
		boolean fullScale = Boolean.getBoolean("spark.bench.full");
		boolean dumpExplain = Boolean.getBoolean("spark.bench.explain");
		int[] partitionSweep = parsePartitions();
		long[] rowCounts = fullScale ? new long[]{100_000L, 1_000_000L} : new long[]{10_000L};
		int warmup = Integer.getInteger("spark.bench.warmup", fullScale ? 3 : 1);
		int measured = Integer.getInteger("spark.bench.iters", fullScale ? 5 : 3);
		System.out.println("=== R15-13 Pure-CTE Spark 4.2.0 Batch Throughput (" + sparkMaster
				+ ", noop sink, 0 UDFs, warmup=" + warmup + ", iters=" + measured + ") ===");
		System.out.println(
				"| Workload | P | Rows | Med Plan | Med Exec | Total Min..Max | Exec Throughput | Exec Cost |");
		System.out.println("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |");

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

		for (int partitions : partitionSweep) {
			for (long n : rowCounts) {
				Dataset<Row> df = spark.range(0, n, 1, partitions).selectExpr(
						"CAST(25 + (pmod(hash(id, 11), 9) * 10) + (pmod(hash(id, 29), 65) - 15) AS DOUBLE) AS driver_speed",
						"CAST(25 + (pmod(hash(id, 11), 9) * 10) AS DOUBLE) AS speed_limit")
						.persist(StorageLevel.MEMORY_ONLY());
				df.count(); // materialize cache before timing
				df.createOrReplaceTempView("traffic_batch_input");
				measurePureCte("small-traffic-violation (2-dec)", trafficSql, n, partitions, warmup, measured,
						dumpExplain);
				df.unpersist();
			}
		}

		// 2. Medium: Apache KIE abigone.dmn (21-decision DRG, 100k & 1M rows)
		Path abigonePath = Path.of("../dmn-benchmarks/src/main/resources/models/cross-provider/medium-abigone.dmn");
		assertThat(abigonePath).as("Required benchmark model medium-abigone.dmn must exist").isRegularFile();
		{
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

			for (int partitions : partitionSweep) {
				for (long n : rowCounts) {
					Dataset<Row> df = spark.range(0, n, 1, partitions).selectExpr(selectExprs.toArray(String[]::new))
							.persist(StorageLevel.MEMORY_ONLY());
					df.count();
					df.createOrReplaceTempView("abigone_batch_input");
					measurePureCte("medium-abigone (21-dec DRG)", abigoneSql, n, partitions, warmup, measured,
							dumpExplain);
					df.unpersist();
				}
			}
		}

		// 3. Big: OMG Ch. 11 Loan Origination (11 decisions, 10 BKMs, 4 nested STRUCT
		// inputs, 100k & 1M rows)
		Path ch11Path = Path
				.of("../dmn-benchmarks/src/main/resources/models/cross-provider/big-ch11-loan-origination.dmn");
		assertThat(ch11Path).as("Required benchmark model big-ch11-loan-origination.dmn must exist").isRegularFile();
		{
			DmnSource ch11Source = new DmnSource(DmnSourceId.of(ch11Path.toUri().toString()),
					Files.readAllBytes(ch11Path));
			DmnCompilationResult ch11Comp = compiler.compile(ch11Source, new InMemoryDmnModelResolver(List.of()),
					DmnCompilerOptions.optimized());
			assertThat(ch11Comp.isSuccess()).isTrue();
			var ch11Model = ch11Comp.compiledModel().orElseThrow();
			RuntimeOptimizedModel ch11Opt = ch11Comp.optimizedRuntimeModel().orElseThrow();

			Map<Integer, String> ch11ColMap = new LinkedHashMap<>();
			ch11ColMap.put(ch11Model.inputSlots().get("Applicant data"), "applicant_data");
			ch11ColMap.put(ch11Model.inputSlots().get("Bureau data"), "bureau_data");
			ch11ColMap.put(ch11Model.inputSlots().get("Requested product"), "requested_product");
			ch11ColMap.put(ch11Model.inputSlots().get("Supporting documents"), "supporting_documents");
			int routingSlot = ch11Model.decisionSlots().get("Routing");

			DmnSparkSqlGeneratorResult ch11Gen = generator.generate(ch11Opt,
					DmnSparkSqlGeneratorOptions.of("ch11_batch_input", false, ch11ColMap));
			String ch11Sql = ch11Gen.sqlFiles().get("Decision_" + routingSlot + ".sql");
			assertThat(ch11Sql).contains("WITH _base_input AS").doesNotContain("dmn_eval_udf");

			for (int partitions : partitionSweep) {
				for (long n : rowCounts) {
					Dataset<Row> df = spark.range(0, n, 1, partitions).selectExpr("named_struct("
							+ "'Age', CAST(19 + pmod(hash(id, 3), 55) AS DOUBLE), "
							+ "'MartitalStatus', CASE WHEN pmod(hash(id, 5), 2) = 0 THEN 'M' ELSE 'S' END, "
							+ "'EmploymentStatus', CASE pmod(hash(id, 7), 4) WHEN 0 THEN 'EMPLOYED' WHEN 1 THEN 'SELF-EMPLOYED' WHEN 2 THEN 'STUDENT' ELSE 'UNEMPLOYED' END, "
							+ "'ExistingCustomer', pmod(hash(id, 13), 3) = 0, " + "'Monthly', named_struct("
							+ "'Income', CAST(3000 + pmod(hash(id, 17), 15) * 1000 AS DOUBLE), "
							+ "'Repayments', CAST(200 + pmod(hash(id, 19), 8) * 350 AS DOUBLE), "
							+ "'Expenses', CAST(1000 + pmod(hash(id, 23), 7) * 400 AS DOUBLE))" + ") AS applicant_data",
							"named_struct(" + "'Bankrupt', pmod(hash(id, 31), 13) = 0, "
									+ "'CreditScore', CAST(500 + pmod(hash(id, 37), 320) AS DOUBLE)"
									+ ") AS bureau_data",
							"named_struct("
									+ "'ProductType', CASE WHEN pmod(hash(id, 41), 5) = 0 THEN 'SPECIAL LOAN' ELSE 'STANDARD LOAN' END, "
									+ "'Rate', CAST(0.030 + pmod(hash(id, 43), 6) * 0.005 AS DOUBLE), "
									+ "'Term', CAST(12 + pmod(hash(id, 47), 5) * 12 AS DOUBLE), "
									+ "'Amount', CAST(20000 + pmod(hash(id, 53), 18) * 15000 AS DOUBLE)"
									+ ") AS requested_product",
							"CASE WHEN pmod(hash(id, 59), 6) = 0 THEN 'NO' ELSE 'YES' END AS supporting_documents")
							.persist(StorageLevel.MEMORY_ONLY());
					df.count();
					df.createOrReplaceTempView("ch11_batch_input");
					measurePureCte("big-ch11-loan-origination", ch11Sql, n, partitions, warmup, measured, dumpExplain);
					df.unpersist();
				}
			}
		}
		System.out.println("=== END SPARK PURE-CTE THROUGHPUT ===");
	}
}
