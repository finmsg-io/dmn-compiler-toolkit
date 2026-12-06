package io.finmsg.dmn.benchmarks.crossprovider;

import io.finmsg.dmn.benchmark.parity.CrossProviderWorkload;
import io.finmsg.dmn.benchmark.parity.DmnBenchmarkEngine;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.finos.fluxnova.bpm.dmn.engine.DmnDecision;
import org.finos.fluxnova.bpm.dmn.engine.DmnDecisionResult;
import org.finos.fluxnova.bpm.dmn.engine.DmnEngine;
import org.finos.fluxnova.bpm.dmn.engine.DmnEngineConfiguration;

/** FINOS Fluxnova DMN 3.1.1 adapter for R14-02 cross-provider benchmarks. */
public final class FluxnovaDmnEngineAdapter implements DmnBenchmarkEngine {

	@Override
	public String engineId() {
		return "finos-fluxnova-3.1.1";
	}

	@Override
	public Category category() {
		return Category.INTERPRETER;
	}

	@Override
	public PreparedWorkload prepare(CrossProviderWorkload workload) throws Exception {
		byte[] xmlBytes;
		try (InputStream is = getClass().getClassLoader().getResourceAsStream(workload.resourcePath())) {
			if (is == null) {
				throw new IllegalArgumentException("Missing resource: " + workload.resourcePath());
			}
			xmlBytes = is.readAllBytes();
		}
		DmnEngine engine = DmnEngineConfiguration.createDefaultDmnEngineConfiguration().buildEngine();
		List<DmnDecision> decisions;
		try {
			decisions = engine.parseDecisions(new ByteArrayInputStream(xmlBytes));
		} catch (RuntimeException e) {
			throw new UnsupportedWorkloadException("Fluxnova parse unsupported: " + e.getMessage());
		}
		DmnDecision target = decisions.stream()
				.filter(d -> workload.targetDecision().equals(d.getName()) || workload.targetDecision().equals(d.getKey()))
				.findFirst()
				.orElseThrow(() -> new UnsupportedWorkloadException(
						"Fluxnova does not expose target decision '" + workload.targetDecision() + "' in " + workload.id()));
		return inputs -> {
			try {
				DmnDecisionResult res = engine.evaluateDecision(target, inputs);
				return res.getSingleEntry();
			} catch (RuntimeException e) {
				throw new UnsupportedWorkloadException("Fluxnova eval unsupported: " + e.getMessage());
			}
		};
	}
}
