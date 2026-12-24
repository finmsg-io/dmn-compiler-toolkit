package io.finmsg.dmn.verifier.ortools;

/**
 * Outcome of a formal CP-SAT decision-table verification proof (ADR-0030).
 */
public enum ProofStatus {
	/**
	 * The property (completeness or disjointness) was mathematically proved by
	 * CP-SAT ({@code INFEASIBLE} counterexample search).
	 */
	PROVED,

	/**
	 * CP-SAT found at least one concrete counterexample witness violating the
	 * property (a gap or an overlap).
	 */
	COUNTEREXAMPLE_FOUND,

	/**
	 * The table contains input types or non-constant expressions outside the exact
	 * CP-SAT encoding boundary; no unsound proof is claimed.
	 */
	UNSUPPORTED,

	/**
	 * The solver reached the configured wall-clock timeout before proving or
	 * disproving the property.
	 */
	TIMEOUT
}
