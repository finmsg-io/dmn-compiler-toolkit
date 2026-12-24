package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import java.util.Map;
import java.util.Set;

/**
 * Service Provider Interface (SPI) for pluggable counterfactual solvers (e.g.,
 * {@code cp-sat} provided by optional module {@code dmn-verifier-ortools},
 * ADR-0030).
 *
 * <p>
 * Discovered via {@link java.util.ServiceLoader} so {@code dmn-compiler} and
 * {@code dmn-runtime} remain completely free of solver dependencies.
 */
public interface DmnCounterfactualSolverProvider {

	/**
	 * Lowercase solver identifier accepted by
	 * {@code dmnc counterfactual --solver <id>} (for example, {@code "cp-sat"}).
	 */
	String solverId();

	/**
	 * Solves for a minimal, runtime-confirmed counterfactual input assignment
	 * producing {@code desiredOutput} on {@code targetDecision} while keeping
	 * {@code immutableFields} fixed.
	 */
	DmnCounterfactualSearcher.CounterfactualResult solve(DmnCompiledModel compiled, Map<String, Object> baseInputs,
			String targetDecision, Object desiredOutput, Set<String> immutableFields, int budget);
}
