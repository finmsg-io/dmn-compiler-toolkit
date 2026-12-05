package io.finmsg.dmn.benchmarks.crossprovider;

import io.finmsg.dmn.benchmark.parity.CrossProviderWorkload;
import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.InMemoryDmnModelResolver;
import io.finmsg.dmn.generator.sparksql.DmnSparkSqlGenerator;
import io.finmsg.dmn.generator.sparksql.DmnSparkSqlGeneratorOptions;
import io.finmsg.dmn.generator.sparksql.DmnSparkSqlGeneratorResult;
import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.spark.sql.Dataset;
import org.apache.spark.sql.Row;
import org.apache.spark.sql.RowFactory;
import org.apache.spark.sql.SparkSession;
import org.apache.spark.sql.types.DataTypes;
import org.apache.spark.sql.types.Metadata;
import org.apache.spark.sql.types.StructField;
import org.apache.spark.sql.types.StructType;
import org.apache.spark.storage.StorageLevel;

/**
 * Pure-CTE Spark SQL 4.2.0 adapter ({@code hybridUdfFallback = false}, zero
 * UDFs) for unified cross-provider parity and batch throughput benchmarks.
 */
public final class SparkSqlPureCteEngineAdapter implements AutoCloseable {

	public record SparkBenchOutcome(String tier, boolean parityPassed, int vectorsChecked, String parityDetail,
			long rowsMeasured, double rowsPerSec, double usPerRow) {
	}

	private final SparkSession spark;
	private final DmnCompiler compiler = new DmnCompiler();
	private final DmnSparkSqlGenerator generator = new DmnSparkSqlGenerator();

	public SparkSqlPureCteEngineAdapter() {
		this.spark = SparkSession.builder().appName("R14-02-CrossProviderSparkSql").master("local[*]")
				.config("spark.ui.enabled", "false").config("spark.sql.shuffle.partitions", "8").getOrCreate();
	}

	public String engineId() {
		return "toolkit-spark-sql-cte-4.2.0";
	}

	public SparkBenchOutcome verifyAndBenchmark(CrossProviderWorkload workload, List<Map<String, Object>> payloads,
			List<Object> expectedOutputs, long batchRows) throws Exception {
		byte[] xmlBytes;
		try (InputStream is = getClass().getClassLoader().getResourceAsStream(workload.resourcePath())) {
			if (is == null) {
				throw new IllegalArgumentException("Missing resource: " + workload.resourcePath());
			}
			xmlBytes = is.readAllBytes();
		}
		DmnSource source = new DmnSource(DmnSourceId.of("urn:crossprovider:" + workload.id()), xmlBytes);
		DmnCompilationResult comp = compiler.compile(source, new InMemoryDmnModelResolver(List.of()),
				DmnCompilerOptions.optimized());
		if (!comp.isSuccess()) {
			throw new IllegalStateException("Compilation failed for " + workload.id());
		}
		var compiled = comp.compiledModel().orElseThrow();
		RuntimeOptimizedModel opt = comp.optimizedRuntimeModel().orElseThrow();
		int targetSlot = compiled.decisionSlots().get(workload.targetDecision());

		String viewName = "spark_parity_" + workload.id().replace('-', '_');
		Map<Integer, String> colMap = buildColumnMap(workload, compiled.inputSlots());
		DmnSparkSqlGeneratorResult gen = generator.generate(opt,
				DmnSparkSqlGeneratorOptions.of(viewName, false, colMap));
		String sql = gen.sqlFiles().get("Decision_" + targetSlot + ".sql");
		if (sql == null || sql.contains("dmn_eval_udf")) {
			throw new IllegalStateException("Expected pure-CTE SQL without UDFs for " + workload.id());
		}

		// 1. Differential parity check on the exact 200 seeded payloads
		Dataset<Row> parityDf = buildParityDataFrame(workload, payloads);
		parityDf.createOrReplaceTempView(viewName);
		List<Row> actualRows = spark.sql(sql).collectAsList();
		if (actualRows.size() != expectedOutputs.size()) {
			return new SparkBenchOutcome(workload.id(), false, payloads.size(),
					"row count mismatch: " + actualRows.size() + " vs " + expectedOutputs.size(), 0, 0, 0);
		}
		for (int i = 0; i < actualRows.size(); i++) {
			Object actual = normalizeSparkValue(actualRows.get(i).get(0));
			Object expected = expectedOutputs.get(i);
			if (!valuesEqual(expected, actual)) {
				return new SparkBenchOutcome(workload.id(), false, payloads.size(),
						"vector#" + i + ": expected=" + expected + " actual=" + actual, 0, 0, 0);
			}
		}

		// 2. Batch throughput measurement (cached in-memory DataFrame + noop sink)
		String benchView = "spark_bench_" + workload.id().replace('-', '_');
		String benchSql = generator.generate(opt, DmnSparkSqlGeneratorOptions.of(benchView, false, colMap)).sqlFiles()
				.get("Decision_" + targetSlot + ".sql");
		Dataset<Row> benchDf = buildBenchDataFrame(workload, batchRows).persist(StorageLevel.MEMORY_ONLY());
		benchDf.count();
		benchDf.createOrReplaceTempView(benchView);

		spark.sql(benchSql).write().format("noop").mode("overwrite").save(); // warmup
		long t0 = System.nanoTime();
		spark.sql(benchSql).write().format("noop").mode("overwrite").save();
		long elapsedNs = System.nanoTime() - t0;
		benchDf.unpersist();

		double rowsPerSec = batchRows / (elapsedNs / 1_000_000_000.0);
		double usPerRow = (elapsedNs / (double) batchRows) / 1_000.0;
		return new SparkBenchOutcome(workload.id(), true, payloads.size(), "PASSED (" + payloads.size() + "/"
				+ payloads.size() + ")", batchRows, rowsPerSec, usPerRow);
	}

	private static boolean valuesEqual(Object expected, Object actual) {
		if (expected == null && actual == null) {
			return true;
		}
		if (expected == null || actual == null) {
			return false;
		}
		if (expected instanceof Number e && actual instanceof Number a) {
			return new BigDecimal(e.toString()).compareTo(new BigDecimal(a.toString())) == 0;
		}
		return expected.equals(actual);
	}

	private static Object normalizeSparkValue(Object v) {
		if (v instanceof Double d) {
			return BigDecimal.valueOf(d);
		}
		if (v instanceof Integer i) {
			return BigDecimal.valueOf(i);
		}
		if (v instanceof Long l) {
			return BigDecimal.valueOf(l);
		}
		return v;
	}

	private static Map<Integer, String> buildColumnMap(CrossProviderWorkload workload,
			Map<String, Integer> inputSlots) {
		Map<Integer, String> colMap = new LinkedHashMap<>();
		switch (workload) {
			case SMALL_TRAFFIC_VIOLATION -> {
				colMap.put(inputSlots.get("Speed"), "driver_speed");
				colMap.put(inputSlots.get("SpeedLimit"), "speed_limit");
			}
			case MEDIUM_ABIGONE -> {
				for (int i = 1; i <= 10; i++) {
					colMap.put(inputSlots.get("input_" + i), "input_" + i);
				}
			}
			case BIG_CH11_LOAN_ORIGINATION -> {
				colMap.put(inputSlots.get("Applicant data"), "applicant_data");
				colMap.put(inputSlots.get("Bureau data"), "bureau_data");
				colMap.put(inputSlots.get("Requested product"), "requested_product");
				colMap.put(inputSlots.get("Supporting documents"), "supporting_documents");
			}
		}
		return colMap;
	}

	@SuppressWarnings("unchecked")
	private Dataset<Row> buildParityDataFrame(CrossProviderWorkload workload, List<Map<String, Object>> payloads) {
		return switch (workload) {
			case SMALL_TRAFFIC_VIOLATION -> {
				StructType schema = new StructType(
						new StructField[]{new StructField("driver_speed", DataTypes.DoubleType, true, Metadata.empty()),
								new StructField("speed_limit", DataTypes.DoubleType, true, Metadata.empty())});
				List<Row> rows = new ArrayList<>(payloads.size());
				for (var p : payloads) {
					rows.add(RowFactory.create(((Number) p.get("Speed")).doubleValue(),
							((Number) p.get("SpeedLimit")).doubleValue()));
				}
				yield spark.createDataFrame(rows, schema);
			}
			case MEDIUM_ABIGONE -> {
				StructField[] fields = new StructField[10];
				for (int i = 0; i < 10; i++) {
					fields[i] = new StructField("input_" + (i + 1), DataTypes.BooleanType, true, Metadata.empty());
				}
				List<Row> rows = new ArrayList<>(payloads.size());
				for (var p : payloads) {
					Object[] vals = new Object[10];
					for (int i = 0; i < 10; i++) {
						vals[i] = p.get("input_" + (i + 1));
					}
					rows.add(RowFactory.create(vals));
				}
				yield spark.createDataFrame(rows, new StructType(fields));
			}
			case BIG_CH11_LOAN_ORIGINATION -> {
				StructType monthlySchema = new StructType(new StructField[]{
						new StructField("Income", DataTypes.DoubleType, true, Metadata.empty()),
						new StructField("Repayments", DataTypes.DoubleType, true, Metadata.empty()),
						new StructField("Expenses", DataTypes.DoubleType, true, Metadata.empty())});
				StructType appSchema = new StructType(new StructField[]{
						new StructField("Age", DataTypes.DoubleType, true, Metadata.empty()),
						new StructField("MartitalStatus", DataTypes.StringType, true, Metadata.empty()),
						new StructField("EmploymentStatus", DataTypes.StringType, true, Metadata.empty()),
						new StructField("ExistingCustomer", DataTypes.BooleanType, true, Metadata.empty()),
						new StructField("Monthly", monthlySchema, true, Metadata.empty())});
				StructType bureauSchema = new StructType(new StructField[]{
						new StructField("Bankrupt", DataTypes.BooleanType, true, Metadata.empty()),
						new StructField("CreditScore", DataTypes.DoubleType, true, Metadata.empty())});
				StructType prodSchema = new StructType(new StructField[]{
						new StructField("ProductType", DataTypes.StringType, true, Metadata.empty()),
						new StructField("Rate", DataTypes.DoubleType, true, Metadata.empty()),
						new StructField("Term", DataTypes.DoubleType, true, Metadata.empty()),
						new StructField("Amount", DataTypes.DoubleType, true, Metadata.empty())});
				StructType schema = new StructType(new StructField[]{
						new StructField("applicant_data", appSchema, true, Metadata.empty()),
						new StructField("bureau_data", bureauSchema, true, Metadata.empty()),
						new StructField("requested_product", prodSchema, true, Metadata.empty()),
						new StructField("supporting_documents", DataTypes.StringType, true, Metadata.empty())});
				List<Row> rows = new ArrayList<>(payloads.size());
				for (var p : payloads) {
					Map<String, Object> app = (Map<String, Object>) p.get("Applicant data");
					Map<String, Object> m = (Map<String, Object>) app.get("Monthly");
					Map<String, Object> b = (Map<String, Object>) p.get("Bureau data");
					Map<String, Object> pr = (Map<String, Object>) p.get("Requested product");
					Row mRow = RowFactory.create(((Number) m.get("Income")).doubleValue(),
							((Number) m.get("Repayments")).doubleValue(), ((Number) m.get("Expenses")).doubleValue());
					Row aRow = RowFactory.create(((Number) app.get("Age")).doubleValue(), app.get("MartitalStatus"),
							app.get("EmploymentStatus"), app.get("ExistingCustomer"), mRow);
					Row bRow = RowFactory.create(b.get("Bankrupt"), ((Number) b.get("CreditScore")).doubleValue());
					Row pRow = RowFactory.create(pr.get("ProductType"), ((Number) pr.get("Rate")).doubleValue(),
							((Number) pr.get("Term")).doubleValue(), ((Number) pr.get("Amount")).doubleValue());
					rows.add(RowFactory.create(aRow, bRow, pRow, p.get("Supporting documents")));
				}
				yield spark.createDataFrame(rows, schema);
			}
		};
	}

	private Dataset<Row> buildBenchDataFrame(CrossProviderWorkload workload, long n) {
		return switch (workload) {
			case SMALL_TRAFFIC_VIOLATION -> spark.range(0, n, 1, 8).selectExpr(
					"CAST(30 + (id % 5) * 10 + ((id * 17) % 55) - 10 AS DOUBLE) AS driver_speed",
					"CAST(30 + (id % 5) * 10 AS DOUBLE) AS speed_limit");
			case MEDIUM_ABIGONE -> {
				String[] exprs = new String[10];
				for (int i = 0; i < 10; i++) {
					exprs[i] = "((id >> " + i + ") & 1) = 1 AS input_" + (i + 1);
				}
				yield spark.range(0, n, 1, 8).selectExpr(exprs);
			}
			case BIG_CH11_LOAN_ORIGINATION -> spark.range(0, n, 1, 8).selectExpr(
					"named_struct('Age', CAST(22 + (id % 45) AS DOUBLE), "
							+ "'MartitalStatus', CASE WHEN (id % 2) = 0 THEN 'M' ELSE 'S' END, "
							+ "'EmploymentStatus', 'EMPLOYED', 'ExistingCustomer', (id % 3) = 0, "
							+ "'Monthly', named_struct('Income', CAST(4000 + (id % 10) * 1000 AS DOUBLE), "
							+ "'Repayments', CAST(500 + (id % 5) * 400 AS DOUBLE), "
							+ "'Expenses', CAST(1500 + (id % 4) * 500 AS DOUBLE))) AS applicant_data",
					"named_struct('Bankrupt', (id % 11) = 0, 'CreditScore', CAST(550 + (id % 250) AS DOUBLE)) AS bureau_data",
					"named_struct('ProductType', 'STANDARD LOAN', 'Rate', CAST(0.045 AS DOUBLE), "
							+ "'Term', CAST(36 AS DOUBLE), 'Amount', CAST(50000 + (id % 10) * 20000 AS DOUBLE)) AS requested_product",
					"'YES' AS supporting_documents");
		};
	}

	@Override
	public void close() {
		spark.stop();
	}
}
