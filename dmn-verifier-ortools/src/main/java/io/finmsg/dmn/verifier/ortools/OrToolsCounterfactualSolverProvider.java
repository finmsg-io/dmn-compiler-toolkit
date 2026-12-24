package io.finmsg.dmn.verifier.ortools;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSearcher;
import io.finmsg.dmn.compiler.fixture.DmnCounterfactualSolverProvider;
import java.util.Map;
import java.util.Set;

/**
 * {@link java.util.ServiceLoader} provider registering {@code --solver cp-sat}
 * for {@code dmnc counterfactual} when {@code dmn-verifier-ortools} is on the
 * classpath.
 */
public final class OrToolsCounterfactualSolverProvider implements DmnCounterfactualSolverProvider {

	@Override
	public String solverId() {
		return "cp-sat";
	}

	@Override
	public DmnCounterfactualSearcher.CounterfactualResult solve(DmnCompiledModel compiled,
			Map<String, Object> baseInputs, String targetDecision, Object desiredOutput, Set<String> immutableFields,
			int budget) {
		return new DmnOrToolsCounterfactualSolver().solve(compiled, baseInputs, targetDecision, desiredOutput,
				immutableFields, DmnVerifierOptions.defaults());
	}
}
