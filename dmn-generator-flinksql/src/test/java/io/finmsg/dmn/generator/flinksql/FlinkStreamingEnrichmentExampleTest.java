package io.finmsg.dmn.generator.flinksql;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.*;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.apache.flink.table.api.DataTypes;
import org.apache.flink.table.api.EnvironmentSettings;
import org.apache.flink.table.api.Table;
import org.apache.flink.table.api.TableEnvironment;
import org.apache.flink.types.Row;
import org.apache.flink.util.CloseableIterator;
import org.junit.jupiter.api.Test;

/**
 * CI-verified Apache Flink append-only streaming enrichment example
 * ({@code R16-09}): covers deterministic valid inputs, null handling, malformed
 * input routing, and explicit model-version pass-through boundary.
 */
class FlinkStreamingEnrichmentExampleTest {

	private static Path exampleDir() {
		Path direct = Path.of("examples", "flink-streaming-enrichment");
		return Files.isDirectory(direct) ? direct : Path.of("..", "examples", "flink-streaming-enrichment").normalize();
	}

	@Test
	void appendOnlyStreamingEnrichmentHandlesValidNullMalformedAndVersionBoundary() throws Exception {
		Path dir = exampleDir();
		Path modelPath = dir.resolve("payment-enrichment-v1.decision");
		DmnSource source = new DmnSource(DmnSourceId.of(modelPath.toUri().toString()), Files.readAllBytes(modelPath));
		DmnCompilationResult compiled = new DmnCompiler().compile(source, new FilesystemDmnModelResolver(dir),
				DmnCompilerOptions.optimized());
		assertThat(compiled.isSuccess()).as("diagnostics: %s", compiled.diagnostics()).isTrue();

		DmnCompiledModel compiledModel = compiled.compiledModel().orElseThrow();
		Map<Integer, String> slotNames = new LinkedHashMap<>();
		compiledModel.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
		compiledModel.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

		DmnFlinkSqlGeneratorOptions opts = DmnFlinkSqlGeneratorOptions.streamingEnrichment("payments_in",
				"payments_out", List.of("event_id", "model_version"), slotNames);
		DmnFlinkSqlGeneratorResult generated = new DmnFlinkSqlGenerator()
				.generate(compiled.optimizedRuntimeModel().orElseThrow(), opts);

		assertThat(generated.allNative()).isTrue();
		assertThat(generated.functions()).isEmpty();
		assertThat(generated.enrichmentJobSql()).startsWith("INSERT INTO `payments_out`");

		TableEnvironment env = TableEnvironment.create(EnvironmentSettings.inStreamingMode());
		Table inputTable = env.fromValues(DataTypes.ROW(DataTypes.FIELD("event_id", DataTypes.STRING()),
				DataTypes.FIELD("model_version", DataTypes.STRING()),
				DataTypes.FIELD("Amount", DataTypes.DECIMAL(38, 10)), DataTypes.FIELD("Currency", DataTypes.STRING()),
				DataTypes.FIELD("Channel", DataTypes.STRING())),
				Row.of("evt-1-valid-low", "payment-enrichment/1.0.0", new BigDecimal("2500"), "EUR", "SEPA"),
				Row.of("evt-2-valid-high", "payment-enrichment/1.0.0", new BigDecimal("75000"), "USD", "WIRE"),
				Row.of("evt-3-null-amount", "payment-enrichment/1.0.0", null, "EUR", "SEPA"),
				Row.of("evt-4-null-currency", "payment-enrichment/1.0.0", new BigDecimal("1000"), null, "SEPA"),
				Row.of("evt-5-malformed-neg", "payment-enrichment/1.0.0", new BigDecimal("-50"), "EUR", "SEPA"),
				Row.of("evt-6-malformed-chan", "payment-enrichment/1.0.0", new BigDecimal("1000"), "EUR", "CRYPTO"));
		env.createTemporaryView("payments_in", inputTable);

		Map<String, Row> byEventId = new LinkedHashMap<>();
		try (CloseableIterator<Row> it = env.executeSql(generated.allDecisionsSql()).collect()) {
			while (it.hasNext()) {
				Row r = it.next();
				byEventId.put((String) r.getField("event_id"), r);
			}
		}

		assertThat(byEventId).hasSize(6);

		assertEvent(byEventId.get("evt-1-valid-low"), "payment-enrichment/1.0.0", "VALID", "LOW", "AUTO_RELEASE");
		assertEvent(byEventId.get("evt-2-valid-high"), "payment-enrichment/1.0.0", "VALID", "HIGH", "MANUAL_REVIEW");
		assertEvent(byEventId.get("evt-3-null-amount"), "payment-enrichment/1.0.0", "MISSING_AMOUNT", "INVALID",
				"QUARANTINE");
		assertEvent(byEventId.get("evt-4-null-currency"), "payment-enrichment/1.0.0", "MISSING_CURRENCY", "INVALID",
				"QUARANTINE");
		assertEvent(byEventId.get("evt-5-malformed-neg"), "payment-enrichment/1.0.0", "MALFORMED_AMOUNT", "INVALID",
				"QUARANTINE");
		assertEvent(byEventId.get("evt-6-malformed-chan"), "payment-enrichment/1.0.0", "MALFORMED_CHANNEL", "INVALID",
				"QUARANTINE");
	}

	private static void assertEvent(Row row, String expectedVersion, String expectedStatus, String expectedTier,
			String expectedAction) {
		assertThat(row).isNotNull();
		assertThat(row.getField("model_version")).isEqualTo(expectedVersion);
		assertThat(row.getField("InputStatus")).isEqualTo(expectedStatus);
		assertThat(row.getField("RiskTier")).isEqualTo(expectedTier);
		assertThat(row.getField("ReleaseAction")).isEqualTo(expectedAction);
	}
}
