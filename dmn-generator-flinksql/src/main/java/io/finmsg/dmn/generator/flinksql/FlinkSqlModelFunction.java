package io.finmsg.dmn.generator.flinksql;

import io.finmsg.dmn.ir.RuntimeDecision;
import io.finmsg.dmn.ir.RuntimeModel;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.flink.table.api.DataTypes;
import org.apache.flink.table.catalog.DataTypeFactory;
import org.apache.flink.table.functions.ScalarFunction;
import org.apache.flink.table.types.inference.TypeInference;
import org.apache.flink.table.types.inference.TypeStrategies;

/**
 * Model-level lossless Apache Flink {@link ScalarFunction} evaluating any
 * decision ID of a {@link RuntimeModel} inside a single multi-row Flink SQL
 * query.
 */
public final class FlinkSqlModelFunction extends ScalarFunction {

	private static final long serialVersionUID = 1L;
	private static final Map<String, RegistryEntry> REGISTRY = new ConcurrentHashMap<>();

	private record RegistryEntry(RuntimeModel model, Map<Integer, Integer> decisionIdToSlot,
			ExternalJavaPolicy policy) {
	}

	private final String registryKey;
	private transient DmnRuntime runtime;

	public FlinkSqlModelFunction(String registryKey, RuntimeModel model, ExternalJavaPolicy externalJavaPolicy) {
		this.registryKey = Objects.requireNonNull(registryKey, "registryKey");
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(externalJavaPolicy, "externalJavaPolicy");
		Map<Integer, Integer> idToSlot = new HashMap<>();
		for (RuntimeDecision dec : model.decisions()) {
			idToSlot.put(dec.id(), dec.resultSlot());
		}
		REGISTRY.put(registryKey, new RegistryEntry(model, Map.copyOf(idToSlot), externalJavaPolicy));
	}

	@Override
	public TypeInference getTypeInference(DataTypeFactory typeFactory) {
		return TypeInference.newBuilder().typedArguments(DataTypes.STRING(), DataTypes.INT())
				.outputTypeStrategy(TypeStrategies.explicit(DataTypes.STRING())).build();
	}

	public String eval(String encodedSlotInputs, Integer decisionId) {
		RegistryEntry entry = REGISTRY.get(registryKey);
		if (entry == null) {
			return FlinkSqlFeelValueCodec.encodeValue(
					new FlinkSqlFeelValueCodec.EncodedError("Unregistered Flink DMN model function: " + registryKey));
		}
		Integer resultSlot = entry.decisionIdToSlot().get(decisionId);
		if (resultSlot == null) {
			return FlinkSqlFeelValueCodec
					.encodeValue(new FlinkSqlFeelValueCodec.EncodedError("Unknown decision id: " + decisionId));
		}
		if (runtime == null) {
			runtime = new DmnRuntime(entry.policy());
		}
		try {
			Map<Integer, Object> slots = FlinkSqlFeelValueCodec.decodeSlotMap(encodedSlotInputs);
			DmnEvaluationResult result = runtime.evaluate(entry.model(), slots);
			return FlinkSqlFeelValueCodec.encodeValue(result.value(resultSlot));
		} catch (Exception ex) {
			return FlinkSqlFeelValueCodec.encodeValue(new FlinkSqlFeelValueCodec.EncodedError(
					ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
		}
	}
}
