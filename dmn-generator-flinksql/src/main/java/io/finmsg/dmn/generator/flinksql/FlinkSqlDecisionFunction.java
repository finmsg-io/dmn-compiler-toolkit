package io.finmsg.dmn.generator.flinksql;

import io.finmsg.dmn.ir.RuntimeDecision;
import io.finmsg.dmn.ir.RuntimeModel;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.flink.table.api.DataTypes;
import org.apache.flink.table.catalog.DataTypeFactory;
import org.apache.flink.table.functions.ScalarFunction;
import org.apache.flink.table.types.inference.TypeInference;
import org.apache.flink.table.types.inference.TypeStrategies;

/**
 * Lossless Apache Flink {@link ScalarFunction} bridge used only when
 * {@code hybridUdfFallback} is enabled for decision subgraphs outside pure
 * stateless Flink SQL.
 *
 * <p>
 * Uses a lightweight key into an in-JVM registry so Flink's planner can
 * serialize the function descriptor without requiring {@link RuntimeModel} to
 * implement {@link java.io.Serializable}.
 */
public final class FlinkSqlDecisionFunction extends ScalarFunction {

	private static final long serialVersionUID = 1L;
	private static final Map<String, RegistryEntry> REGISTRY = new ConcurrentHashMap<>();

	private record RegistryEntry(RuntimeModel model, int resultSlot, ExternalJavaPolicy policy) {
	}

	private final String registryKey;
	private final int decisionId;
	private transient DmnRuntime runtime;

	public FlinkSqlDecisionFunction(String registryKey, RuntimeModel model, int decisionId,
			ExternalJavaPolicy externalJavaPolicy) {
		this.registryKey = Objects.requireNonNull(registryKey, "registryKey");
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(externalJavaPolicy, "externalJavaPolicy");
		this.decisionId = decisionId;
		int slot = model.decisions().stream().filter(d -> d.id() == decisionId).findFirst()
				.map(RuntimeDecision::resultSlot)
				.orElseThrow(() -> new IllegalArgumentException("Unknown decision id: " + decisionId));
		REGISTRY.put(registryKey, new RegistryEntry(model, slot, externalJavaPolicy));
	}

	public int decisionId() {
		return decisionId;
	}

	@Override
	public TypeInference getTypeInference(DataTypeFactory typeFactory) {
		return TypeInference.newBuilder().typedArguments(DataTypes.STRING())
				.outputTypeStrategy(TypeStrategies.explicit(DataTypes.STRING())).build();
	}

	public String eval(String encodedSlotInputs) {
		RegistryEntry entry = REGISTRY.get(registryKey);
		if (entry == null) {
			return FlinkSqlFeelValueCodec.encodeValue(
					new FlinkSqlFeelValueCodec.EncodedError("Unregistered Flink DMN function: " + registryKey));
		}
		if (runtime == null) {
			runtime = new DmnRuntime(entry.policy());
		}
		try {
			Map<Integer, Object> slots = FlinkSqlFeelValueCodec.decodeSlotMap(encodedSlotInputs);
			DmnEvaluationResult result = runtime.evaluate(entry.model(), slots);
			return FlinkSqlFeelValueCodec.encodeValue(result.value(entry.resultSlot()));
		} catch (Exception ex) {
			return FlinkSqlFeelValueCodec.encodeValue(new FlinkSqlFeelValueCodec.EncodedError(
					ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
		}
	}
}
