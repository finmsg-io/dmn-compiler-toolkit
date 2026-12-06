package io.finmsg.dmn.benchmark.parity;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Verifies the R14-01 3-tier seeded benchmark corpus and differential semantic
 * parity oracle across Small ({@code traffic-violation}), Medium (Apache KIE
 * {@code abigone.dmn}), and Big (OMG DMN Chapter 11 Loan Origination).
 */
class CrossProviderParityOracleTest {

	@Test
	void allThreeTiersAchieveExactParityBetweenInterpreterAndGeneratedJava() throws Exception {
		DifferentialParityOracle oracle = new DifferentialParityOracle();
		DmnBenchmarkEngine ref = ToolkitBenchmarkEngines.interpreter();
		DmnBenchmarkEngine genJava = ToolkitBenchmarkEngines.generatedJava();

		for (CrossProviderWorkload tier : CrossProviderWorkload.values()) {
			var report = oracle.verify(tier, 20261205L, 200, ref, List.of(genJava));
			assertTrue(report.allSupportedPassed(), "Parity failed for " + tier.id() + ": " + report.outcomes());
			assertEquals(2, report.outcomes().size());
			assertEquals(DifferentialParityOracle.Status.PASSED, report.outcomes().get(1).status(),
					"Generated Java mismatch on " + tier.id() + ": " + report.outcomes().get(1).detail());
			assertEquals(200, report.outcomes().get(1).vectorsChecked());
		}
	}
}
