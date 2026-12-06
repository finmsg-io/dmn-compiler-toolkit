package io.finmsg.dmn.generator.sparksql;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.InMemoryDmnModelResolver;
import io.finmsg.dmn.ir.RuntimeModel;
import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.spark.sql.Dataset;
import org.apache.spark.sql.Row;
import org.apache.spark.sql.RowFactory;
import org.apache.spark.sql.SparkSession;
import org.apache.spark.sql.streaming.StreamingQuery;
import org.apache.spark.sql.streaming.Trigger;
import org.apache.spark.sql.types.DataTypes;
import org.apache.spark.sql.types.Metadata;
import org.apache.spark.sql.types.StructField;
import org.apache.spark.sql.types.StructType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * R14-02 pure-CTE Spark SQL multi-table batch and Structured Streaming
 * integration harness.
 *
 * <p>
 * Verifies that generated pure-CTE SQL ({@code hybridUdfFallback = false}, zero
 * UDFs) executes natively over multi-table joins in both batch and Structured
 * Streaming modes with exact row-by-row semantic parity against
 * {@link DmnRuntime}.
 */
class SparkSqlMultiTableBatchAndStreamingIntegrationTest {

	private static final String TRAFFIC_DRG_DMN = """
			<?xml version="1.0" encoding="UTF-8"?>
			<definitions xmlns="https://www.omg.org/spec/DMN/20191111/MODEL/"
			             id="def-traffic-multitable"
			             name="Traffic Violation Multi-Table DRG"
			             namespace="urn:finmsg:r14:spark-multitable">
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
			        <inputExpression id="ie-excess" typeRef="number">
			          <text>Driver Speed - Speed Limit</text>
			        </inputExpression>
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
			        <inputExpression id="ie-pts" typeRef="number">
			          <text>Violation Points</text>
			        </inputExpression>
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
	private final DmnRuntime dmnRuntime = new DmnRuntime();

	@BeforeAll
	static void setupSpark() {
		spark = SparkSession.builder().appName("R14-02-PureCteMultiTableBatchAndStreaming").master("local[1]")
				.config("spark.ui.enabled", "false").config("spark.sql.shuffle.partitions", "1")
				.config("spark.sql.streaming.checkpointFileManagerClass", InMemoryCheckpointFileManager.class.getName())
				.getOrCreate();
		processing = SparkSqlProcessingAccounting.attach(spark);
	}

	@AfterAll
	static void tearDownSpark() throws java.util.concurrent.TimeoutException {
		if (spark != null) {
			try {
				processing.report(spark, "SparkSqlMultiTableBatchAndStreamingIntegrationTest");
			} finally {
				spark.stop();
			}
		}
	}

	private record CompiledSparkFixture(RuntimeModel runtimeModel, int speedSlot, int limitSlot, int actionSlot,
			String pureCteSql) {
	}

	private CompiledSparkFixture compileForView(String viewName) {
		DmnSource source = new DmnSource(DmnSourceId.of("urn:finmsg:r14:spark-multitable"),
				TRAFFIC_DRG_DMN.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult compilation = compiler.compile(source, new InMemoryDmnModelResolver(List.of()),
				DmnCompilerOptions.optimized());
		assertThat(compilation.isSuccess()).isTrue();

		var compiledModel = compilation.compiledModel().orElseThrow();
		RuntimeOptimizedModel optimized = compilation.optimizedRuntimeModel().orElseThrow();
		int speedSlot = compiledModel.inputSlots().get("Driver Speed");
		int limitSlot = compiledModel.inputSlots().get("Speed Limit");
		int actionSlot = compiledModel.decisionSlots().get("Enforcement Action");

		Map<Integer, String> columnMapping = Map.of(speedSlot, "driver_speed", limitSlot, "speed_limit");
		DmnSparkSqlGeneratorOptions options = DmnSparkSqlGeneratorOptions.of(viewName, false, columnMapping);
		DmnSparkSqlGeneratorResult gen = generator.generate(optimized, options);

		String targetFile = "Decision_" + actionSlot + ".sql";
		assertThat(gen.sqlFiles()).containsKey(targetFile);
		String sql = gen.sqlFiles().get(targetFile);
		assertThat(sql).contains("WITH _base_input AS");
		assertThat(sql).contains("FROM " + viewName);
		assertThat(sql).doesNotContain("dmn_eval_udf");

		return new CompiledSparkFixture(optimized.model(), speedSlot, limitSlot, actionSlot, sql);
	}

	private String expectedAction(CompiledSparkFixture fixture, double driverSpeed, double speedLimit) {
		Map<Integer, Object> inputs = new LinkedHashMap<>();
		inputs.put(fixture.speedSlot(), BigDecimal.valueOf(driverSpeed));
		inputs.put(fixture.limitSlot(), BigDecimal.valueOf(speedLimit));
		DmnEvaluationResult res = dmnRuntime.evaluate(fixture.runtimeModel(), inputs);
		return (String) res.decisionValue(fixture.actionSlot());
	}

	private void registerRoadSegmentsTable(String tableName) {
		StructType segmentSchema = new StructType(
				new StructField[]{new StructField("segment_id", DataTypes.StringType, false, Metadata.empty()),
						new StructField("speed_limit", DataTypes.DoubleType, false, Metadata.empty())});
		List<Row> segments = List.of(RowFactory.create("SEG-CITY", 30.0), RowFactory.create("SEG-URBAN", 50.0),
				RowFactory.create("SEG-HWY", 65.0), RowFactory.create("SEG-EXP", 80.0));
		spark.createDataFrame(segments, segmentSchema).createOrReplaceTempView(tableName);
	}

	@Test
	void batchMultiTableJoinMatchesDmnRuntimeExactly() {
		registerRoadSegmentsTable("road_segments_batch");

		StructType eventSchema = new StructType(
				new StructField[]{new StructField("event_id", DataTypes.IntegerType, false, Metadata.empty()),
						new StructField("segment_id", DataTypes.StringType, false, Metadata.empty()),
						new StructField("driver_speed", DataTypes.DoubleType, false, Metadata.empty())});

		String[] segmentIds = {"SEG-CITY", "SEG-URBAN", "SEG-HWY", "SEG-EXP"};
		double[] segmentLimits = {30.0, 50.0, 65.0, 80.0};
		double[] deltas = {-5.0, 0.0, 5.0, 10.0, 15.0, 20.0, 25.0, 30.0, 42.0};

		List<Row> events = new java.util.ArrayList<>();
		Map<Integer, double[]> expectedInputs = new LinkedHashMap<>();
		int id = 1;
		for (int s = 0; s < segmentIds.length; s++) {
			for (double delta : deltas) {
				double speed = segmentLimits[s] + delta;
				events.add(RowFactory.create(id, segmentIds[s], speed));
				expectedInputs.put(id, new double[]{speed, segmentLimits[s]});
				id++;
			}
		}
		spark.createDataFrame(events, eventSchema).createOrReplaceTempView("driver_events_batch");

		// Multi-table join view feeding pure-CTE generated Spark SQL
		spark.sql("""
				SELECT e.event_id, e.driver_speed, r.speed_limit
				FROM driver_events_batch e
				INNER JOIN road_segments_batch r ON e.segment_id = r.segment_id
				ORDER BY e.event_id
				""").createOrReplaceTempView("joined_traffic_batch");

		CompiledSparkFixture fixture = compileForView("joined_traffic_batch");
		List<Row> actualRows = spark.sql(fixture.pureCteSql()).collectAsList();

		assertThat(actualRows).hasSize(expectedInputs.size());
		for (int i = 0; i < actualRows.size(); i++) {
			double[] pair = expectedInputs.get(i + 1);
			String expected = expectedAction(fixture, pair[0], pair[1]);
			assertThat(actualRows.get(i).getString(0))
					.as("batch row %d (speed=%.1f, limit=%.1f)", i + 1, pair[0], pair[1]).isEqualTo(expected);
		}
	}

	@Test
	void structuredStreamingMultiTableJoinMatchesDmnRuntimeExactly() throws Exception {
		registerRoadSegmentsTable("road_segments_stream");

		// Deterministic 9-event streaming source via Spark's built-in rate-micro-batch
		// source (zero Hadoop winutils/filesystem dependency on Windows/Linux/macOS).
		Dataset<Row> rateStream = spark.readStream().format("rate-micro-batch").option("rowsPerBatch", "9")
				.option("numPartitions", "1").load();

		// Project each streamed tick (0..8) into a realistic (event_id, segment_id,
		// driver_speed) telemetry event covering all 4 road segments and all 4 rule
		// buckets.
		Dataset<Row> streamEvents = rateStream.selectExpr("CAST(value AS INT) AS event_id",
				"CASE CAST(value AS INT) " + "WHEN 0 THEN 'SEG-CITY' WHEN 1 THEN 'SEG-CITY' "
						+ "WHEN 2 THEN 'SEG-URBAN' WHEN 3 THEN 'SEG-HWY' "
						+ "WHEN 4 THEN 'SEG-EXP' WHEN 5 THEN 'SEG-URBAN' "
						+ "WHEN 6 THEN 'SEG-HWY' WHEN 7 THEN 'SEG-EXP' ELSE 'SEG-CITY' END AS segment_id",
				"CASE CAST(value AS INT) " + "WHEN 0 THEN 28.0 WHEN 1 THEN 35.0 " + "WHEN 2 THEN 65.0 WHEN 3 THEN 90.0 "
						+ "WHEN 4 THEN 125.0 WHEN 5 THEN 50.0 "
						+ "WHEN 6 THEN 75.0 WHEN 7 THEN 105.0 ELSE 70.0 END AS driver_speed");

		Dataset<Row> staticSegments = spark.table("road_segments_stream");

		// Stream-static multi-table join registered as a streaming temp view
		Dataset<Row> joinedStream = streamEvents.join(staticSegments, "segment_id").select("event_id", "driver_speed",
				"speed_limit");
		joinedStream.createOrReplaceTempView("joined_traffic_stream");

		CompiledSparkFixture fixture = compileForView("joined_traffic_stream");
		Dataset<Row> streamingDecisions = spark.sql(fixture.pureCteSql());
		assertThat(streamingDecisions.isStreaming()).isTrue();

		StreamingQuery query = streamingDecisions.writeStream().format("memory").queryName("dmn_stream_sink")
				.outputMode("append").trigger(Trigger.AvailableNow()).start();
		query.awaitTermination();

		List<Row> streamedRows = spark.sql("SELECT * FROM dmn_stream_sink").collectAsList();
		assertThat(streamedRows).hasSize(9);

		// Verify exact multiset parity against DmnRuntime
		Map<String, Long> actualCounts = new LinkedHashMap<>();
		for (Row row : streamedRows) {
			actualCounts.merge(row.getString(0), 1L, Long::sum);
		}

		double[][] allPairs = {{28.0, 30.0}, {35.0, 30.0}, {65.0, 50.0}, {90.0, 65.0}, {125.0, 80.0}, {50.0, 50.0},
				{75.0, 65.0}, {105.0, 80.0}, {70.0, 30.0}};
		Map<String, Long> expectedCounts = new LinkedHashMap<>();
		for (double[] pair : allPairs) {
			expectedCounts.merge(expectedAction(fixture, pair[0], pair[1]), 1L, Long::sum);
		}
		assertThat(actualCounts).isEqualTo(expectedCounts);
	}
}
