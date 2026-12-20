package io.finmsg.dmn.generator.flinksql;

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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.configuration.RestOptions;
import org.apache.flink.runtime.minicluster.MiniCluster;
import org.apache.flink.runtime.minicluster.MiniClusterConfiguration;
import org.apache.flink.table.api.EnvironmentSettings;
import org.apache.flink.table.api.TableEnvironment;
import org.apache.flink.types.Row;
import org.apache.flink.util.CloseableIterator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Pure-CTE Apache Flink 2.3.1 SQL batch &amp; streaming throughput benchmark
 * (zero UDFs, built-in {@code datagen} sequence source &amp; {@code blackhole}
 * sink, parameterized parallelism, median/min/max reporting, separate planning
 * vs. execution timing, and zero-{@code Exchange} physical plan verification).
 *
 * <p>
 * System properties:
 * <ul>
 * <li>{@code -Dflink.bench.full=true} — scale to 100k and 1M rows (default: 10k
 * rows)</li>
 * <li>{@code -Dflink.bench.parallelism=1,4} — comma-separated parallelism sweep
 * (default: {@code 4})</li>
 * <li>{@code -Dflink.bench.mode=batch|streaming} — execution mode (default:
 * {@code batch})</li>
 * <li>{@code -Dflink.bench.warmup=N} / {@code -Dflink.bench.iters=N} — warmup
 * and measured iterations</li>
 * <li>{@code -Dflink.bench.explain=true} — print Calcite/Flink physical
 * plan</li>
 * </ul>
 */
class FlinkSqlPureCteBatchThroughputTest {

	private static final String TRAFFIC_DRG_DMN = """
			<?xml version="1.0" encoding="UTF-8"?>
			<definitions xmlns="https://www.omg.org/spec/DMN/20191111/MODEL/"
			             id="def-traffic-bench"
			             name="Traffic Violation Batch DRG"
			             namespace="urn:finmsg:r15:flink-bench">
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

	private static MiniCluster sharedCluster;
	private static int sharedRestPort;

	@BeforeAll
	static void startSharedMiniCluster() throws Exception {
		Configuration clusterConf = new Configuration();
		clusterConf.set(RestOptions.BIND_PORT, "0");
		clusterConf.setString("rest.address", "127.0.0.1");
		int maxSlots = Math.max(8, Runtime.getRuntime().availableProcessors() * 2);
		MiniClusterConfiguration cfg = new MiniClusterConfiguration.Builder().setNumTaskManagers(1)
				.setNumSlotsPerTaskManager(maxSlots).setConfiguration(clusterConf).build();
		sharedCluster = new MiniCluster(cfg);
		sharedCluster.start();
		sharedRestPort = sharedCluster.getRestAddress().get().getPort();
	}

	@AfterAll
	static void stopSharedMiniCluster() throws Exception {
		if (sharedCluster != null) {
			sharedCluster.close();
		}
	}

	private final DmnCompiler compiler = new DmnCompiler();
	private final DmnFlinkSqlGenerator generator = new DmnFlinkSqlGenerator();

	private static TableEnvironment createEnv(boolean streaming, int parallelism) {
		Configuration cfg = new Configuration();
		cfg.setString("execution.target", "remote");
		cfg.setString("rest.address", "127.0.0.1");
		cfg.set(RestOptions.PORT, sharedRestPort);
		cfg.setString("table.exec.resource.default-parallelism", String.valueOf(parallelism));
		cfg.setString("pipeline.object-reuse", "true");
		EnvironmentSettings settings = (streaming
				? EnvironmentSettings.newInstance().inStreamingMode()
				: EnvironmentSettings.newInstance().inBatchMode()).withConfiguration(cfg).build();
		return TableEnvironment.create(settings);
	}

	private static int[] parseParallelism() {
		String prop = System.getProperty("flink.bench.parallelism", "4").trim();
		String[] parts = prop.split(",");
		int[] out = new int[parts.length];
		for (int i = 0; i < parts.length; i++) {
			out[i] = Integer.parseInt(parts[i].trim());
		}
		return out;
	}

	private static Path resolveCrossProviderModel(String filename) {
		Path rel = Path.of("..", "dmn-benchmarks", "src", "main", "resources", "models", "cross-provider", filename);
		if (Files.isRegularFile(rel)) {
			return rel;
		}
		return Path.of("dmn-benchmarks", "src", "main", "resources", "models", "cross-provider", filename);
	}

	private void measurePureCte(TableEnvironment env, String label, String decisionSql, String targetCol,
			String sinkTableName, String sinkColType, long rowCount, int parallelism, int warmupIters,
			int measuredIters, boolean dumpExplain, boolean requireZeroHashExchanges) throws Exception {
		env.executeSql("DROP TEMPORARY TABLE IF EXISTS `" + sinkTableName + "`");
		env.executeSql("CREATE TEMPORARY TABLE `" + sinkTableName + "` (`" + targetCol + "` " + sinkColType
				+ ") WITH ('connector' = 'blackhole')");

		String insertSql = "INSERT INTO `" + sinkTableName + "` SELECT `" + targetCol + "` FROM (" + decisionSql
				+ ") AS _out";

		// Inspect physical plan for hash-shuffle Exchanges
		String plan = env.explainSql(insertSql);
		int hashExchanges = countOccurrences(plan, "Exchange(distribution=[hash");
		if (requireZeroHashExchanges) {
			assertThat(hashExchanges)
					.as("Pure-CTE per-row Flink evaluation should not introduce hash-shuffle Exchanges").isZero();
		}
		if (dumpExplain) {
			System.out.println("--- FLINK EXPLAIN: " + label + " (P=" + parallelism + ") ---");
			System.out.println(plan);
		}

		// Verify exact output row count parity on a bounded count query
		try (CloseableIterator<Row> it = env.executeSql("SELECT COUNT(*) FROM (" + decisionSql + ") AS _t").collect()) {
			assertThat(it.hasNext()).isTrue();
			assertThat(((Number) it.next().getField(0)).longValue()).isEqualTo(rowCount);
		}

		// Warmup Calcite/Janino codegen & HotSpot C2
		for (int w = 0; w < warmupIters; w++) {
			env.executeSql(insertSql).await();
		}

		long[] planNs = new long[measuredIters];
		long[] execNs = new long[measuredIters];
		for (int m = 0; m < measuredIters; m++) {
			long t0 = System.nanoTime();
			env.explainSql(insertSql);
			long t1 = System.nanoTime();
			env.executeSql(insertSql).await();
			long t2 = System.nanoTime();
			planNs[m] = t1 - t0;
			execNs[m] = t2 - t1;
		}
		Arrays.sort(planNs);
		Arrays.sort(execNs);
		double medianPlanMs = planNs[measuredIters / 2] / 1_000_000.0;
		double medianExecMs = execNs[measuredIters / 2] / 1_000_000.0;
		double minExecMs = execNs[0] / 1_000_000.0;
		double maxExecMs = execNs[measuredIters - 1] / 1_000_000.0;
		double rowsPerSec = rowCount / (medianExecMs / 1_000.0);
		double nsPerRow = execNs[measuredIters / 2] / (double) rowCount;
		System.out.printf(Locale.ROOT,
				"| %-32s | %2d | %2d | %,10d | %6.2f ms | %8.2f ms | %6.2f..%6.2f ms | %,14.0f rows/s | %8.1f ns/row |%n",
				label, parallelism, hashExchanges, rowCount, medianPlanMs, medianExecMs, minExecMs, maxExecMs,
				rowsPerSec, nsPerRow);
	}

	private static int countOccurrences(String haystack, String needle) {
		int count = 0;
		int idx = 0;
		while ((idx = haystack.indexOf(needle, idx)) >= 0) {
			count++;
			idx += needle.length();
		}
		return count;
	}

	private static void registerSeqSource(TableEnvironment env, String seqTable, long rowCount) {
		env.executeSql("DROP TEMPORARY TABLE IF EXISTS `" + seqTable + "`");
		env.executeSql("CREATE TEMPORARY TABLE `" + seqTable + "` (id BIGINT) WITH (" + "'connector' = 'datagen', "
				+ "'rows-per-second' = '100000000', " + "'number-of-rows' = '" + rowCount + "', "
				+ "'fields.id.kind' = 'sequence', " + "'fields.id.start' = '0', " + "'fields.id.end' = '"
				+ (rowCount - 1) + "')");
	}

	@Test
	void pureCteBatchThroughputThreeTierCorpus() throws Exception {
		boolean fullScale = Boolean.getBoolean("flink.bench.full");
		boolean dumpExplain = Boolean.getBoolean("flink.bench.explain");
		boolean streaming = "streaming".equalsIgnoreCase(System.getProperty("flink.bench.mode", "batch").trim());
		int[] parallelisms = parseParallelism();
		long[] rowCounts = fullScale ? new long[]{100_000L, 1_000_000L} : new long[]{10_000L};
		int warmup = Integer.getInteger("flink.bench.warmup", fullScale ? 2 : 1);
		int measured = Integer.getInteger("flink.bench.iters", fullScale ? 5 : 3);

		System.out.println("=== R15 Flink 2.3.1 Pure-CTE Throughput (" + (streaming ? "STREAMING" : "BATCH")
				+ ", datagen -> blackhole, 0 UDFs, warmup=" + warmup + ", iters=" + measured + ") ===");
		System.out.println(
				"| Workload | P | HashEx | Rows | Med Plan | Med Exec | Exec Min..Max | Exec Throughput | Exec Cost |");
		System.out.println("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |");

		// 1. Small: Traffic Violation 2-decision DRG
		DmnSource trafficSource = new DmnSource(DmnSourceId.of("urn:finmsg:r15:flink-bench"),
				TRAFFIC_DRG_DMN.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult trafficComp = compiler.compile(trafficSource, new InMemoryDmnModelResolver(List.of()),
				DmnCompilerOptions.optimized());
		assertThat(trafficComp.isSuccess()).isTrue();
		var trafficModel = trafficComp.compiledModel().orElseThrow();
		int speedSlot = trafficModel.inputSlots().get("Driver Speed");
		int limitSlot = trafficModel.inputSlots().get("Speed Limit");
		int actionSlot = trafficModel.decisionSlots().get("Enforcement Action");

		DmnFlinkSqlGeneratorResult trafficGen = generator.generate(trafficComp.optimizedRuntimeModel().orElseThrow(),
				DmnFlinkSqlGeneratorOptions.pureCte("traffic_batch_input",
						Map.of(speedSlot, "driver_speed", limitSlot, "speed_limit", actionSlot, "enforcement_action")));
		assertThat(trafficGen.allNative()).isTrue();
		assertThat(trafficGen.functions()).isEmpty();
		String trafficSql = trafficGen.sqlFiles().get("Decision_" + actionSlot + ".sql");
		assertThat(trafficSql).contains("cte_0 AS (");

		DmnFlinkSqlGeneratorOptions compactOpts = DmnFlinkSqlGeneratorOptions.autoCompactDecimal(
				trafficComp.optimizedRuntimeModel().orElseThrow(), "traffic_batch_compact_input",
				Map.of(speedSlot, "driver_speed", limitSlot, "speed_limit", actionSlot, "enforcement_action"));
		DmnFlinkSqlGeneratorResult trafficCompactGen = generator
				.generate(trafficComp.optimizedRuntimeModel().orElseThrow(), compactOpts);
		assertThat(trafficCompactGen.allNative()).isTrue();
		String trafficCompactSql = trafficCompactGen.sqlFiles().get("Decision_" + actionSlot + ".sql");

		for (int p : parallelisms) {
			TableEnvironment env = createEnv(streaming, p);
			for (long n : rowCounts) {
				registerSeqSource(env, "traffic_seq", n);
				env.executeSql("DROP TEMPORARY VIEW IF EXISTS `traffic_batch_input`");
				env.executeSql("CREATE TEMPORARY VIEW `traffic_batch_input` AS SELECT "
						+ "CAST(25 + MOD(id * 11, 9) * 10 + (MOD(id * 29, 65) - 15) AS DECIMAL(38, 10)) AS `driver_speed`, "
						+ "CAST(25 + MOD(id * 11, 9) * 10 AS DECIMAL(38, 10)) AS `speed_limit` "
						+ "FROM `traffic_seq`");
				measurePureCte(env, "small-traffic (DECIMAL(38,10))", trafficSql, "enforcement_action", "traffic_sink",
						"STRING", n, p, warmup, measured, dumpExplain, true);

				env.executeSql("DROP TEMPORARY VIEW IF EXISTS `traffic_batch_compact_input`");
				env.executeSql("CREATE TEMPORARY VIEW `traffic_batch_compact_input` AS SELECT "
						+ "CAST(25 + MOD(id * 11, 9) * 10 + (MOD(id * 29, 65) - 15) AS " + compactOpts.decimalTypeSql()
						+ ") AS `driver_speed`, " + "CAST(25 + MOD(id * 11, 9) * 10 AS " + compactOpts.decimalTypeSql()
						+ ") AS `speed_limit` " + "FROM `traffic_seq`");
				measurePureCte(env, "small-traffic (" + compactOpts.decimalTypeSql() + ")", trafficCompactSql,
						"enforcement_action", "traffic_compact_sink", "STRING", n, p, warmup, measured, dumpExplain,
						true);
			}
		}

		// 2. Medium: Apache KIE abigone.dmn (21-decision DRG)
		Path abigonePath = resolveCrossProviderModel("medium-abigone.dmn");
		assertThat(abigonePath).as("Required benchmark model medium-abigone.dmn must exist").isRegularFile();
		DmnCompilationResult abigoneComp = compiler.compile(
				new DmnSource(DmnSourceId.of(abigonePath.toUri().toString()), Files.readAllBytes(abigonePath)),
				new InMemoryDmnModelResolver(List.of()), DmnCompilerOptions.optimized());
		assertThat(abigoneComp.isSuccess()).isTrue();
		var abigoneModel = abigoneComp.compiledModel().orElseThrow();
		RuntimeOptimizedModel abigoneOpt = abigoneComp.optimizedRuntimeModel().orElseThrow();

		Map<Integer, String> abigoneColMap = new LinkedHashMap<>();
		List<String> abigoneSelects = new ArrayList<>();
		int idx = 0;
		for (var entry : abigoneModel.inputSlots().entrySet()) {
			String col = "in_" + idx;
			abigoneColMap.put(entry.getValue(), col);
			long bit = 1L << Math.min(idx, 30);
			abigoneSelects.add("(MOD(CAST(id / " + bit + " AS BIGINT), 2) = 1) AS `" + col + "`");
			idx++;
		}
		int rootSlot = abigoneModel.decisionSlots().get("rootDecision");
		abigoneColMap.put(rootSlot, "root_decision");
		DmnFlinkSqlGeneratorResult abigoneGen = generator.generate(abigoneOpt,
				DmnFlinkSqlGeneratorOptions.pureCte("abigone_batch_input", abigoneColMap));
		assertThat(abigoneGen.allNative()).isTrue();
		assertThat(abigoneGen.functions()).isEmpty();
		String abigoneSql = abigoneGen.sqlFiles().get("Decision_" + rootSlot + ".sql");
		assertThat(abigoneSql).contains("cte_0 AS (");

		for (int p : parallelisms) {
			TableEnvironment env = createEnv(streaming, p);
			for (long n : rowCounts) {
				registerSeqSource(env, "abigone_seq", n);
				env.executeSql("DROP TEMPORARY VIEW IF EXISTS `abigone_batch_input`");
				env.executeSql("CREATE TEMPORARY VIEW `abigone_batch_input` AS SELECT "
						+ String.join(", ", abigoneSelects) + " FROM `abigone_seq`");
				measurePureCte(env, "medium-abigone (21-dec DRG)", abigoneSql, "root_decision", "abigone_sink",
						"BOOLEAN", n, p, warmup, measured, dumpExplain, true);
			}
		}

		// 3. Big: OMG Ch. 11 Loan Origination (11 decisions, 10 BKMs, 4 nested ROW
		// inputs)
		Path ch11Path = resolveCrossProviderModel("big-ch11-loan-origination.dmn");
		assertThat(ch11Path).as("Required benchmark model big-ch11-loan-origination.dmn must exist").isRegularFile();
		DmnCompilationResult ch11Comp = compiler.compile(
				new DmnSource(DmnSourceId.of(ch11Path.toUri().toString()), Files.readAllBytes(ch11Path)),
				new InMemoryDmnModelResolver(List.of()), DmnCompilerOptions.optimized());
		assertThat(ch11Comp.isSuccess()).isTrue();
		var ch11Model = ch11Comp.compiledModel().orElseThrow();
		RuntimeOptimizedModel ch11Opt = ch11Comp.optimizedRuntimeModel().orElseThrow();

		Map<Integer, String> ch11ColMap = new LinkedHashMap<>();
		ch11ColMap.put(ch11Model.inputSlots().get("Applicant data"), "applicant_data");
		ch11ColMap.put(ch11Model.inputSlots().get("Bureau data"), "bureau_data");
		ch11ColMap.put(ch11Model.inputSlots().get("Requested product"), "requested_product");
		ch11ColMap.put(ch11Model.inputSlots().get("Supporting documents"), "supporting_documents");
		int routingSlot = ch11Model.decisionSlots().get("Routing");
		ch11ColMap.put(routingSlot, "routing");

		DmnFlinkSqlGeneratorResult ch11Gen = generator.generate(ch11Opt,
				DmnFlinkSqlGeneratorOptions.pureCte("ch11_batch_input", ch11ColMap));
		assertThat(ch11Gen.allNative()).isTrue();
		assertThat(ch11Gen.functions()).isEmpty();
		String ch11Sql = ch11Gen.sqlFiles().get("Decision_" + routingSlot + ".sql");
		assertThat(ch11Sql).contains("cte_0 AS (");

		for (int p : parallelisms) {
			TableEnvironment env = createEnv(streaming, p);
			for (long n : rowCounts) {
				registerSeqSource(env, "ch11_seq", n);
				env.executeSql("DROP TEMPORARY VIEW IF EXISTS `ch11_batch_input`");
				env.executeSql("CREATE TEMPORARY VIEW `ch11_batch_input` AS SELECT " + "CAST(ROW("
						+ "CAST(19 + MOD(id * 3, 55) AS DECIMAL(38, 10)), "
						+ "CASE WHEN MOD(id * 5, 2) = 0 THEN 'M' ELSE 'S' END, "
						+ "CASE MOD(id * 7, 4) WHEN 0 THEN 'EMPLOYED' WHEN 1 THEN 'SELF-EMPLOYED' WHEN 2 THEN 'STUDENT' ELSE 'UNEMPLOYED' END, "
						+ "(MOD(id * 13, 3) = 0), " + "ROW("
						+ "CAST(3000 + MOD(id * 17, 15) * 1000 AS DECIMAL(38, 10)), "
						+ "CAST(200 + MOD(id * 19, 8) * 350 AS DECIMAL(38, 10)), "
						+ "CAST(1000 + MOD(id * 23, 7) * 400 AS DECIMAL(38, 10))"
						+ ")) AS ROW<`Age` DECIMAL(38, 10), `MartitalStatus` STRING, `EmploymentStatus` STRING, `ExistingCustomer` BOOLEAN, "
						+ "`Monthly` ROW<`Income` DECIMAL(38, 10), `Repayments` DECIMAL(38, 10), `Expenses` DECIMAL(38, 10)>>) AS `applicant_data`, "
						+ "CAST(ROW(" + "(MOD(id * 31, 13) = 0), " + "CAST(500 + MOD(id * 37, 320) AS DECIMAL(38, 10))"
						+ ") AS ROW<`Bankrupt` BOOLEAN, `CreditScore` DECIMAL(38, 10)>) AS `bureau_data`, "
						+ "CAST(ROW(" + "CASE WHEN MOD(id * 41, 5) = 0 THEN 'SPECIAL LOAN' ELSE 'STANDARD LOAN' END, "
						+ "CAST(0.030 + MOD(id * 43, 6) * 0.005 AS DECIMAL(38, 10)), "
						+ "CAST(12 + MOD(id * 47, 5) * 12 AS DECIMAL(38, 10)), "
						+ "CAST(20000 + MOD(id * 53, 18) * 15000 AS DECIMAL(38, 10))"
						+ ") AS ROW<`ProductType` STRING, `Rate` DECIMAL(38, 10), `Term` DECIMAL(38, 10), `Amount` DECIMAL(38, 10)>) AS `requested_product`, "
						+ "CASE WHEN MOD(id * 59, 6) = 0 THEN 'NO' ELSE 'YES' END AS `supporting_documents` "
						+ "FROM `ch11_seq`");
				measurePureCte(env, "big-ch11-loan-origination", ch11Sql, "routing", "ch11_sink", "STRING", n, p,
						warmup, measured, dumpExplain, true);
			}
		}

		System.out.println("=== END FLINK PURE-CTE THROUGHPUT ===");
	}
}
