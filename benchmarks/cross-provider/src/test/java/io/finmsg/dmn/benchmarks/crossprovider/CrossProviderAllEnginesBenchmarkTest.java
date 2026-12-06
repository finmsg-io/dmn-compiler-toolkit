package io.finmsg.dmn.benchmarks.crossprovider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.finmsg.dmn.benchmark.parity.CrossProviderWorkload;
import io.finmsg.dmn.benchmark.parity.DifferentialParityOracle;
import io.finmsg.dmn.benchmark.parity.DmnBenchmarkEngine;
import io.finmsg.dmn.benchmark.parity.ToolkitBenchmarkEngines;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Unified R14-02 cross-provider parity & throughput benchmark suite covering
 * all JVM engines (Toolkit Generated Java, Toolkit Interpreter, Apache KIE
 * 10.2.0, Goldman Sachs jDMN 10.2.0 AOT & Interpreter, FINOS Fluxnova 3.1.1)
 * PLUS Pure-CTE Spark SQL 4.2.0 (0 UDFs) in a single test run.
 */
class CrossProviderAllEnginesBenchmarkTest {

	private static final long SEED = 20261205L;
	private static final int PARITY_VECTORS = 200;
	private static final int WARMUP_ITERS = 2_000;
	private static final int MEASURED_ITERS = 10_000;
	private static final long SPARK_BATCH_ROWS = 100_000L;

	@Test
	void unifiedCrossProviderSuiteWithFluxnovaAndSparkSql() throws Exception {
		DmnBenchmarkEngine oracleEngine = ToolkitBenchmarkEngines.interpreter();
		List<DmnBenchmarkEngine> candidates = List.of(ToolkitBenchmarkEngines.generatedJava(),
				new JdmnAotEngineAdapter(), new KieDmnEngineAdapter(), new JdmnEngineAdapter(),
				new FluxnovaDmnEngineAdapter());
		List<DmnBenchmarkEngine> allJvmEngines = new ArrayList<>();
		allJvmEngines.add(oracleEngine);
		allJvmEngines.addAll(candidates);
		DifferentialParityOracle oracle = new DifferentialParityOracle();

		System.out.println("\n=== R14-02 Unified Cross-Provider Suite (incl. FINOS Fluxnova 3.1.1 & Pure-CTE Spark SQL 4.2.0) ===");
		System.out.println("| Tier | Engine | Category | Parity (200 vectors) | Throughput | Mean Latency |");
		System.out.println("| --- | --- | --- | --- | ---: | ---: |");

		try (SparkSqlPureCteEngineAdapter sparkAdapter = new SparkSqlPureCteEngineAdapter()) {
			for (CrossProviderWorkload workload : CrossProviderWorkload.values()) {
				List<Map<String, Object>> payloads = workload.generatePayloads(SEED, PARITY_VECTORS);

				// Compute canonical expected outputs for Spark SQL differential parity
				DmnBenchmarkEngine.PreparedWorkload oraclePrepared = oracleEngine.prepare(workload);
				List<Object> expected = new ArrayList<>(payloads.size());
				for (var p : payloads) {
					expected.add(oraclePrepared.evaluateTarget(p));
				}

				// 1. Run all JVM engines (including FINOS Fluxnova 3.1.1)
				var parity = oracle.verify(workload, SEED, PARITY_VECTORS, oracleEngine, candidates);
				for (int i = 0; i < parity.outcomes().size(); i++) {
					DmnBenchmarkEngine engine = allJvmEngines.get(i);
					var report = parity.outcomes().get(i);
					if (engine.engineId().startsWith("toolkit-")) {
						assertEquals(DifferentialParityOracle.Status.PASSED, report.status(),
								"Toolkit engine failed parity on " + workload.id() + ": " + report.detail());
					}
					if (report.status() == DifferentialParityOracle.Status.PASSED) {
						DmnBenchmarkEngine.PreparedWorkload prepared = engine.prepare(workload);
						for (int w = 0; w < WARMUP_ITERS; w++) {
							prepared.evaluateTarget(payloads.get(w % payloads.size()));
						}
						long t0 = System.nanoTime();
						for (int m = 0; m < MEASURED_ITERS; m++) {
							prepared.evaluateTarget(payloads.get(m % payloads.size()));
						}
						long elapsedNs = System.nanoTime() - t0;
						double ops = MEASURED_ITERS / (elapsedNs / 1_000_000_000.0);
						double us = (elapsedNs / (double) MEASURED_ITERS) / 1_000.0;
						System.out.printf(Locale.ROOT, "| %s | `%s` | %s | PASSED (%d/%d) | %,10.0f ops/s | %7.2f us |%n",
								workload.id(), engine.engineId(), engine.category(), PARITY_VECTORS, PARITY_VECTORS,
								ops, us);
					} else {
						System.out.printf(Locale.ROOT, "| %s | `%s` | %s | %s (%s) | — | — |%n", workload.id(),
								engine.engineId(), engine.category(), report.status(), report.detail());
					}
				}

				// 2. Run Pure-CTE Spark SQL 4.2.0 (0 UDFs) with exact 200-vector parity + 100k-row batch throughput
				var sparkOutcome = sparkAdapter.verifyAndBenchmark(workload, payloads, expected, SPARK_BATCH_ROWS);
				assertTrue(sparkOutcome.parityPassed(),
						"Pure-CTE Spark SQL parity failed on " + workload.id() + ": " + sparkOutcome.parityDetail());
				System.out.printf(Locale.ROOT,
						"| %s | `%s` | COMPILER (Spark CTE, 0 UDF) | %s | %,10.0f rows/s | %7.2f us/row |%n",
						workload.id(), sparkAdapter.engineId(), sparkOutcome.parityDetail(),
						sparkOutcome.rowsPerSec(), sparkOutcome.usPerRow());
			}
		}
		System.out.println("=== END UNIFIED CROSS-PROVIDER REPORT ===\n");
	}
}
