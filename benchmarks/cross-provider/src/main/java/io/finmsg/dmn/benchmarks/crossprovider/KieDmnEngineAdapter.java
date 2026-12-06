package io.finmsg.dmn.benchmarks.crossprovider;

import io.finmsg.dmn.benchmark.parity.CrossProviderWorkload;
import io.finmsg.dmn.benchmark.parity.DmnBenchmarkEngine;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.kie.api.io.Resource;
import org.kie.dmn.api.core.DMNContext;
import org.kie.dmn.api.core.DMNDecisionResult;
import org.kie.dmn.api.core.DMNModel;
import org.kie.dmn.api.core.DMNResult;
import org.kie.dmn.api.core.DMNRuntime;
import org.kie.dmn.core.internal.utils.DMNRuntimeBuilder;
import org.kie.internal.io.ResourceFactory;

/** Apache KIE / Kogito DMN 10.2.0 adapter for R14-02 cross-provider benchmarks. */
public final class KieDmnEngineAdapter implements DmnBenchmarkEngine {

	@Override
	public String engineId() {
		return "apache-kie-10.2.0";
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
		Resource resource = ResourceFactory.newByteArrayResource(xmlBytes);
		resource.setSourcePath(workload.resourcePath());
		DMNRuntime runtime = DMNRuntimeBuilder.fromDefaults().buildConfiguration()
				.fromResources(List.of(resource)).getOrElseThrow(RuntimeException::new);
		DMNModel model = runtime.getModels().stream().findFirst()
				.orElseThrow(() -> new IllegalStateException("No DMN model loaded by KIE for " + workload.id()));
		String target = workload.targetDecision();
		return inputs -> {
			DMNContext ctx = runtime.newContext();
			for (var entry : inputs.entrySet()) {
				ctx.set(entry.getKey(), entry.getValue());
			}
			DMNResult result = runtime.evaluateByName(model, ctx, target);
			DMNDecisionResult dec = result.getDecisionResultByName(target);
			return dec == null ? null : dec.getResult();
		};
	}
}
