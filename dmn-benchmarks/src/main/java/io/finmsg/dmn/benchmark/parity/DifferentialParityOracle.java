package io.finmsg.dmn.benchmark.parity;

import java.math.BigDecimal;
import java.util.*;

/**
 * Mandatory pre-benchmark differential semantic parity oracle (R14-01 /
 * IDEA-016). Evaluates every seeded vector across the reference engine and all
 * candidate engines; any engine failing parity is explicitly flagged before
 * performance timings may be reported.
 */
public final class DifferentialParityOracle {

	public enum Status {
		PASSED, MISMATCH, UNSUPPORTED_CONSTRUCT, ERROR
	}

	public record EngineOutcome(String engineId, DmnBenchmarkEngine.Category category, Status status,
			int vectorsChecked, int mismatches, String detail) {
	}

	public record WorkloadParityReport(CrossProviderWorkload workload, long seed, int vectorCount,
			List<EngineOutcome> outcomes) {
		public boolean allSupportedPassed() {
			return outcomes.stream()
					.allMatch(o -> o.status() == Status.PASSED || o.status() == Status.UNSUPPORTED_CONSTRUCT);
		}
	}

	public WorkloadParityReport verify(CrossProviderWorkload workload, long seed, int vectorCount,
			DmnBenchmarkEngine referenceEngine, List<DmnBenchmarkEngine> candidates) throws Exception {
		List<Map<String, Object>> payloads = workload.generatePayloads(seed, vectorCount);
		DmnBenchmarkEngine.PreparedWorkload refPrepared = referenceEngine.prepare(workload);
		List<Object> expected = new ArrayList<>(vectorCount);
		for (Map<String, Object> payload : payloads) {
			expected.add(refPrepared.evaluateTarget(payload));
		}

		List<EngineOutcome> outcomes = new ArrayList<>();
		outcomes.add(new EngineOutcome(referenceEngine.engineId(), referenceEngine.category(), Status.PASSED,
				vectorCount, 0, "Reference oracle"));

		for (DmnBenchmarkEngine candidate : candidates) {
			try {
				DmnBenchmarkEngine.PreparedWorkload candPrepared = candidate.prepare(workload);
				int mismatches = 0;
				String firstDetail = "";
				for (int i = 0; i < payloads.size(); i++) {
					Object actual = candPrepared.evaluateTarget(payloads.get(i));
					if (!canonicalEquals(expected.get(i), actual)) {
						mismatches++;
						if (firstDetail.isEmpty()) {
							firstDetail = "vector#" + i + ": expected=" + expected.get(i) + " actual=" + actual;
						}
					}
				}
				outcomes.add(new EngineOutcome(candidate.engineId(), candidate.category(),
						mismatches == 0 ? Status.PASSED : Status.MISMATCH, vectorCount, mismatches,
						mismatches == 0 ? "Exact parity" : firstDetail));
			} catch (DmnBenchmarkEngine.UnsupportedWorkloadException e) {
				outcomes.add(new EngineOutcome(candidate.engineId(), candidate.category(), Status.UNSUPPORTED_CONSTRUCT,
						0, 0, e.getMessage()));
			} catch (Exception e) {
				outcomes.add(new EngineOutcome(candidate.engineId(), candidate.category(), Status.ERROR, 0, 0,
						e.getClass().getSimpleName() + ": " + e.getMessage()));
			}
		}
		return new WorkloadParityReport(workload, seed, vectorCount, List.copyOf(outcomes));
	}

	public static boolean canonicalEquals(Object a, Object b) {
		if (a == b) {
			return true;
		}
		if (a == null || b == null) {
			return false;
		}
		if (a instanceof Number na && b instanceof Number nb) {
			return toBigDecimal(na).compareTo(toBigDecimal(nb)) == 0;
		}
		if (a instanceof Map<?, ?> ma && b instanceof Map<?, ?> mb) {
			if (ma.size() != mb.size()) {
				return false;
			}
			for (var entry : ma.entrySet()) {
				if (!mb.containsKey(entry.getKey()) || !canonicalEquals(entry.getValue(), mb.get(entry.getKey()))) {
					return false;
				}
			}
			return true;
		}
		if (a instanceof List<?> la && b instanceof List<?> lb) {
			if (la.size() != lb.size()) {
				return false;
			}
			for (int i = 0; i < la.size(); i++) {
				if (!canonicalEquals(la.get(i), lb.get(i))) {
					return false;
				}
			}
			return true;
		}
		return Objects.equals(a, b);
	}

	private static BigDecimal toBigDecimal(Number n) {
		if (n instanceof BigDecimal bd) {
			return bd;
		}
		if (n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte) {
			return BigDecimal.valueOf(n.longValue());
		}
		return BigDecimal.valueOf(n.doubleValue());
	}
}
