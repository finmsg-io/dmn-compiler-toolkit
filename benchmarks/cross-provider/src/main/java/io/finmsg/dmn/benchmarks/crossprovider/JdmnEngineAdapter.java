package io.finmsg.dmn.benchmarks.crossprovider;

import com.gs.dmn.DMNModelRepository;
import com.gs.dmn.QualifiedName;
import com.gs.dmn.ast.TDefinitions;
import com.gs.dmn.dialect.JavaTimeDMNDialectDefinition;
import com.gs.dmn.log.NopBuildLogger;
import com.gs.dmn.runtime.Context;
import com.gs.dmn.runtime.interpreter.DMNInterpreter;
import com.gs.dmn.runtime.interpreter.EvaluationContext;
import com.gs.dmn.runtime.interpreter.Result;
import com.gs.dmn.serialization.xstream.XMLDMNSerializer;
import com.gs.dmn.transformation.InputParameters;
import io.finmsg.dmn.benchmark.parity.CrossProviderWorkload;
import io.finmsg.dmn.benchmark.parity.DmnBenchmarkEngine;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Goldman Sachs jDMN 10.2.0 interpreter adapter for R14-02 cross-provider benchmarks. */
public final class JdmnEngineAdapter implements DmnBenchmarkEngine {

	@Override
	public String engineId() {
		return "goldmansachs-jdmn-10.2.0";
	}

	@Override
	public Category category() {
		return Category.INTERPRETER;
	}

	@Override
	public PreparedWorkload prepare(CrossProviderWorkload workload) throws Exception {
		InputParameters params = new InputParameters(Map.of());
		XMLDMNSerializer serializer = new XMLDMNSerializer(new NopBuildLogger(), params);
		TDefinitions defs;
		try (InputStream is = getClass().getClassLoader().getResourceAsStream(workload.resourcePath())) {
			if (is == null) {
				throw new IllegalArgumentException("Missing resource: " + workload.resourcePath());
			}
			defs = serializer.readModel(new InputStreamReader(is, StandardCharsets.UTF_8));
		}
		DMNModelRepository repository = new DMNModelRepository(defs);
		JavaTimeDMNDialectDefinition dialect = new JavaTimeDMNDialectDefinition();
		DMNInterpreter<?, ?, ?, ?, ?> interpreter = dialect.createDMNInterpreter(repository, params);
		String modelName = defs.getName();
		String namespace = defs.getNamespace();
		String target = workload.targetDecision();
		return inputs -> {
			Map<QualifiedName, Object> bindings = new LinkedHashMap<>();
			for (var entry : inputs.entrySet()) {
				bindings.put(QualifiedName.toQualifiedName(namespace, entry.getKey()), toJdmnValue(entry.getValue()));
			}
			EvaluationContext ctx = EvaluationContext.makeDecisionEvaluationContext(null, bindings);
			Result res = interpreter.evaluateDecision(namespace, target, ctx);
			return Result.value(res);
		};
	}

	@SuppressWarnings("unchecked")
	private static Object toJdmnValue(Object val) {
		if (val instanceof Map<?, ?> map) {
			Context ctx = new Context();
			for (var e : ((Map<String, Object>) map).entrySet()) {
				ctx.add(e.getKey(), toJdmnValue(e.getValue()));
			}
			return ctx;
		}
		return val;
	}
}
