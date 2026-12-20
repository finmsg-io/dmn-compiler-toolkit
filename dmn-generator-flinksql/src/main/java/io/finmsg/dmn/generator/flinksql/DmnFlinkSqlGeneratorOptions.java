package io.finmsg.dmn.generator.flinksql;

import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import io.finmsg.dmn.ir.sql.SqlNumericNarrowing;
import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Configuration options for Apache Flink SQL pure-CTE and hybrid generation.
 */
public record DmnFlinkSqlGeneratorOptions(String inputTableName, Optional<String> sinkTableName,
		List<String> passthroughColumns, Map<Integer, String> customSlotNames, boolean hybridUdfFallback,
		ExternalJavaPolicy externalJavaPolicy, int decimalPrecision, int decimalScale) {

	public static final int DEFAULT_DECIMAL_PRECISION = 38;
	public static final int DEFAULT_DECIMAL_SCALE = 10;

	public DmnFlinkSqlGeneratorOptions {
		Objects.requireNonNull(inputTableName, "inputTableName");
		if (inputTableName.isBlank()) {
			throw new IllegalArgumentException("inputTableName must not be blank.");
		}
		sinkTableName = Objects.requireNonNull(sinkTableName, "sinkTableName");
		if (sinkTableName.isPresent() && sinkTableName.get().isBlank()) {
			throw new IllegalArgumentException("sinkTableName must not be blank when present.");
		}
		passthroughColumns = List.copyOf(Objects.requireNonNull(passthroughColumns, "passthroughColumns"));
		customSlotNames = Map.copyOf(Objects.requireNonNull(customSlotNames, "customSlotNames"));
		Objects.requireNonNull(externalJavaPolicy, "externalJavaPolicy");
		if (decimalPrecision < 1 || decimalPrecision > 38) {
			throw new IllegalArgumentException("decimalPrecision must be in [1, 38].");
		}
		if (decimalScale < 0 || decimalScale > decimalPrecision) {
			throw new IllegalArgumentException("decimalScale must be in [0, decimalPrecision].");
		}
	}

	public static DmnFlinkSqlGeneratorOptions defaults() {
		return new DmnFlinkSqlGeneratorOptions("input_stream", Optional.empty(), List.of(), Map.of(), false,
				ExternalJavaPolicy.denyAll(), DEFAULT_DECIMAL_PRECISION, DEFAULT_DECIMAL_SCALE);
	}

	public static DmnFlinkSqlGeneratorOptions pureCte(String inputTableName, Map<Integer, String> customSlotNames) {
		return new DmnFlinkSqlGeneratorOptions(inputTableName, Optional.empty(), List.of(), customSlotNames, false,
				ExternalJavaPolicy.denyAll(), DEFAULT_DECIMAL_PRECISION, DEFAULT_DECIMAL_SCALE);
	}

	public static DmnFlinkSqlGeneratorOptions hybrid(String inputTableName, Map<Integer, String> customSlotNames,
			ExternalJavaPolicy policy) {
		return new DmnFlinkSqlGeneratorOptions(inputTableName, Optional.empty(), List.of(), customSlotNames, true,
				policy, DEFAULT_DECIMAL_PRECISION, DEFAULT_DECIMAL_SCALE);
	}

	public static DmnFlinkSqlGeneratorOptions streamingEnrichment(String inputTableName, String sinkTableName,
			List<String> passthroughColumns, Map<Integer, String> customSlotNames) {
		return new DmnFlinkSqlGeneratorOptions(inputTableName, Optional.of(sinkTableName), passthroughColumns,
				customSlotNames, false, ExternalJavaPolicy.denyAll(), DEFAULT_DECIMAL_PRECISION, DEFAULT_DECIMAL_SCALE);
	}

	/**
	 * Compact 64-bit unboxed decimal profile ({@code DECIMAL(18, 4)}) where Flink's
	 * {@code DecimalData} stores values in primitive {@code long} registers with
	 * zero heap {@code BigDecimal} allocation ({@code SQL-OPT-02}).
	 */
	public static DmnFlinkSqlGeneratorOptions compactDecimal(String inputTableName,
			Map<Integer, String> customSlotNames) {
		return new DmnFlinkSqlGeneratorOptions(inputTableName, Optional.empty(), List.of(), customSlotNames, false,
				ExternalJavaPolicy.denyAll(), SqlNumericNarrowing.COMPACT_DECIMAL_PRECISION, 4);
	}

	/**
	 * Automatically narrows {@code DECIMAL(38, 10)} to compact unboxed
	 * {@code DECIMAL(18, s)} when {@link SqlNumericNarrowing#inferCompactDecimal}
	 * proves the model's numeric literals and operators fit safely in 18 digits.
	 */
	public static DmnFlinkSqlGeneratorOptions autoCompactDecimal(RuntimeOptimizedModel model, String inputTableName,
			Map<Integer, String> customSlotNames) {
		SqlNumericNarrowing.DecimalSpec spec = SqlNumericNarrowing.inferCompactDecimal(model);
		return new DmnFlinkSqlGeneratorOptions(inputTableName, Optional.empty(), List.of(), customSlotNames, false,
				ExternalJavaPolicy.denyAll(), spec.precision(), spec.scale());
	}

	public DmnFlinkSqlGeneratorOptions withDecimalPrecision(int precision, int scale) {
		return new DmnFlinkSqlGeneratorOptions(inputTableName, sinkTableName, passthroughColumns, customSlotNames,
				hybridUdfFallback, externalJavaPolicy, precision, scale);
	}

	public String decimalTypeSql() {
		return "DECIMAL(" + decimalPrecision + ", " + decimalScale + ")";
	}
}
