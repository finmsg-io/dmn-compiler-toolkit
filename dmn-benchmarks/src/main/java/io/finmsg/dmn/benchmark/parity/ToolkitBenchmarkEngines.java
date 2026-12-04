package io.finmsg.dmn.benchmark.parity;

import io.finmsg.dmn.benchmark.provider.ReferenceModelRegistry;
import io.finmsg.dmn.benchmark.provider.ReferenceModelRegistry.CompiledModelHolder;
import io.finmsg.dmn.ir.RuntimeModel;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import java.util.Map;

/**
 * Built-in Toolkit engine adapters ({@code toolkit-interpreter} and
 * {@code toolkit-generated-java}) for the R14-01 parity oracle.
 */
public final class ToolkitBenchmarkEngines {

	private ToolkitBenchmarkEngines() {
	}

	public static DmnBenchmarkEngine interpreter() {
		return new DmnBenchmarkEngine() {
			@Override
			public String engineId() {
				return "toolkit-interpreter";
			}

			@Override
			public Category category() {
				return Category.INTERPRETER;
			}

			@Override
			public PreparedWorkload prepare(CrossProviderWorkload workload) throws Exception {
				CompiledModelHolder holder = ReferenceModelRegistry.loadFromClasspath(workload.resourcePath());
				RuntimeModel runtimeModel = holder.compilationResult().optimizedRuntimeModel().orElseThrow().model();
				int targetSlot = holder.decisionSlotMapping().get(workload.targetDecision());
				DmnRuntime runtime = new DmnRuntime();
				return inputs -> {
					Map<Integer, Object> slotMap = ReferenceModelRegistry.buildInterpreterSlotMap(holder, inputs);
					DmnEvaluationResult res = runtime.evaluate(runtimeModel, slotMap);
					return res.decisionValue(targetSlot);
				};
			}
		};
	}

	public static DmnBenchmarkEngine generatedJava() {
		return new DmnBenchmarkEngine() {
			@Override
			public String engineId() {
				return "toolkit-generated-java";
			}

			@Override
			public Category category() {
				return Category.COMPILER;
			}

			@Override
			public PreparedWorkload prepare(CrossProviderWorkload workload) throws Exception {
				CompiledModelHolder holder = ReferenceModelRegistry.loadFromClasspath(workload.resourcePath());
				int targetSlot = holder.decisionSlotMapping().get(workload.targetDecision());
				return inputs -> {
					Object[] slots = ReferenceModelRegistry.buildInputSlots(holder, inputs);
					Object[] outputs = holder.evaluateDirect(slots);
					return outputs[targetSlot];
				};
			}
		};
	}
}
