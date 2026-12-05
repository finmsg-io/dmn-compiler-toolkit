package io.finmsg.dmn.benchmarks.crossprovider;

import static org.junit.jupiter.api.Assertions.*;

import io.finmsg.dmn.benchmark.parity.CrossProviderWorkload;
import io.finmsg.dmn.benchmark.parity.DifferentialParityOracle;
import io.finmsg.dmn.benchmark.parity.DmnBenchmarkEngine;
import io.finmsg.dmn.benchmark.parity.ToolkitBenchmarkEngines;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * R14-02 parity-gated cross-provider benchmark comparing DMN Compiler Toolkit
 * (1.3.0) against Apache KIE 10.2.0, Goldman Sachs jDMN 10.2.0, and FINOS
 * Fluxnova 3.1.1 across Small (Traffic Violation), Medium (KIE abigone), and
 * Big (OMG Chapter 11) DMN 1.3 workloads.
 */
class CrossProviderComparativeBenchmarkTest {

	private static final long SEED = 20261205L;
	private static final int PARITY_VECTORS = 200;
	private static final int WARMUP_EVALS = 2_000;
	private static final int MEASURED_EVALS = 10_000;

	@Test
	void runParityGatedCrossProviderBenchmark() throws Exception {
		DifferentialParityOracle oracle = new DifferentialParityOracle();
		DmnBenchmarkEngine reference = ToolkitBenchmarkEngines.interpreter();
		List<DmnBenchmarkEngine> candidates = List.of(
				ToolkitBenchmarkEngines.generatedJava(),
				new JdmnAotEngineAdapter(),
				new KieDmnEngineAdapter(),
				new JdmnEngineAdapter(),
				new FluxnovaDmnEngineAdapter());

		System.out.println("\n=== R14-02 Cross-Provider Parity & Throughput Report (JDK "
				+ System.getProperty("java.version") + ") ===");
		System.out.println("| Tier | Engine | Category | Parity | Throughput (ops/s) | Mean Latency (us/op) |");
		System.out.println("| --- | --- | --- | --- | ---: | ---: |");

		for (CrossProviderWorkload tier : CrossProviderWorkload.values()) {
			var parity = oracle.verify(tier, SEED, PARITY_VECTORS, reference, candidates);
			List<Map<String, Object>> payloads = tier.generatePayloads(SEED, 1_000);

			List<DmnBenchmarkEngine> allEngines = new ArrayList<>();
			allEngines.add(reference);
			allEngines.addAll(candidates);

			for (int i = 0; i < parity.outcomes().size(); i++) {
				var outcome = parity.outcomes().get(i);
				DmnBenchmarkEngine engine = allEngines.get(i);
				if (outcome.status() == DifferentialParityOracle.Status.PASSED) {
					var prepared = engine.prepare(tier);
					long sink = 0;
					for (int w = 0; w < WARMUP_EVALS; w++) {
						Object v = prepared.evaluateTarget(payloads.get(w % payloads.size()));
						if (v != null) {
							sink += v.hashCode();
						}
					}
					long t0 = System.nanoTime();
					for (int m = 0; m < MEASURED_EVALS; m++) {
						Object v = prepared.evaluateTarget(payloads.get(m % payloads.size()));
						if (v != null) {
							sink += v.hashCode();
						}
					}
					long elapsedNs = System.nanoTime() - t0;
					if (sink == Long.MIN_VALUE) {
						System.out.print("");
					}
					double opsPerSec = MEASURED_EVALS / (elapsedNs / 1_000_000_000.0);
					double usPerOp = (elapsedNs / (double) MEASURED_EVALS) / 1_000.0;
					System.out.printf(Locale.ROOT, "| %s | `%s` | %s | PASSED (%d/%d) | %,12.0f | %8.2f |%n",
							tier.id(), engine.engineId(), engine.category(), outcome.vectorsChecked(), PARITY_VECTORS,
							opsPerSec, usPerOp);
				} else {
					System.out.printf(Locale.ROOT, "| %s | `%s` | %s | %s (%s) | — | — |%n",
							tier.id(), engine.engineId(), engine.category(), outcome.status(), outcome.detail());
				}
			}
			// Toolkit generated Java must ALWAYS pass 100% parity
			assertEquals(DifferentialParityOracle.Status.PASSED, parity.outcomes().get(1).status(),
					"Toolkit generated Java must match interpreter on " + tier.id());
		}
		System.out.println("=== END REPORT ===\n");
	}
}
