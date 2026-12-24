package io.finmsg.dmn.verifier.ortools;

/**
 * Configuration options for {@link DmnOrToolsVerifier}.
 *
 * @param timeoutSeconds
 *            per-query CP-SAT wall-clock timeout in seconds (must be
 *            {@code > 0})
 * @param maxGapWitnesses
 *            maximum number of distinct gap counterexamples to enumerate
 * @param maxOverlapWitnesses
 *            maximum number of distinct overlapping rule-pair counterexamples
 *            to enumerate
 * @param checkOverlapsForAllHitPolicies
 *            when {@code true}, also reports rule overlaps for {@code FIRST},
 *            {@code PRIORITY}, and {@code COLLECT} tables (not only
 *            {@code UNIQUE} and {@code ANY})
 * @param randomSeed
 *            deterministic CP-SAT PRNG seed
 */
public record DmnVerifierOptions(double timeoutSeconds, int maxGapWitnesses, int maxOverlapWitnesses,
		boolean checkOverlapsForAllHitPolicies, int randomSeed) {

	public DmnVerifierOptions {
		if (timeoutSeconds <= 0.0 || Double.isNaN(timeoutSeconds) || Double.isInfinite(timeoutSeconds)) {
			throw new IllegalArgumentException("timeoutSeconds must be finite and > 0");
		}
		if (maxGapWitnesses < 1) {
			throw new IllegalArgumentException("maxGapWitnesses must be >= 1");
		}
		if (maxOverlapWitnesses < 1) {
			throw new IllegalArgumentException("maxOverlapWitnesses must be >= 1");
		}
	}

	public static DmnVerifierOptions defaults() {
		return new DmnVerifierOptions(5.0, 5, 5, false, 42);
	}

	public DmnVerifierOptions withTimeoutSeconds(double seconds) {
		return new DmnVerifierOptions(seconds, maxGapWitnesses, maxOverlapWitnesses, checkOverlapsForAllHitPolicies,
				randomSeed);
	}

	public DmnVerifierOptions withCheckOverlapsForAllHitPolicies(boolean checkAll) {
		return new DmnVerifierOptions(timeoutSeconds, maxGapWitnesses, maxOverlapWitnesses, checkAll, randomSeed);
	}
}
