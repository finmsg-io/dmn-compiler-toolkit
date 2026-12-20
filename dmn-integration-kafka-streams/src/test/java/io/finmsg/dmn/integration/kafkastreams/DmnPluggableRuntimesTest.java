package io.finmsg.dmn.integration.kafkastreams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.Test;

/**
 * Verifies ADR-0023 pluggable Kafka Streams execution runtimes: atomic
 * {@link DmnReloadableEvaluator} hot-reloading, sandboxed pure-Java
 * {@link DmnWasmEvaluator} (Chicory), and {@link DmnRustFfmEvaluator} Linux
 * guard / native invocation.
 */
class DmnPluggableRuntimesTest {

	@Test
	void hotReloadsEvaluatorAtomicallyMidStreamAndUpdatesAuditHeaders() {
		DmnKafkaStreamsEvaluator v1 = DmnKafkaStreamsEvaluator.forFunction("Action", "sha256:v1-digest", "1.0.0",
				inputs -> ((BigDecimal) inputs.get("Amount")).compareTo(BigDecimal.valueOf(1000)) > 0
						? "REVIEW_V1"
						: "APPROVE_V1");
		DmnKafkaStreamsEvaluator v2 = DmnKafkaStreamsEvaluator.forFunction("Action", "sha256:v2-digest", "2.0.0",
				inputs -> ((BigDecimal) inputs.get("Amount")).compareTo(BigDecimal.valueOf(500)) > 0
						? "REVIEW_V2"
						: "APPROVE_V2");

		DmnReloadableEvaluator reloadable = DmnReloadableEvaluator.of(v1);
		assertThat(reloadable.currentModelDigest()).isEqualTo("sha256:v1-digest");
		assertThat(reloadable.currentModelVersion()).isEqualTo("1.0.0");

		Serde<DmnOutcomeEnvelope> outcomeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();
		StreamsBuilder builder = new StreamsBuilder();
		DmnKafkaStreamsTopology
				.enrichJson(builder.stream("policy.in", Consumed.with(Serdes.String(), Serdes.String())), reloadable)
				.to("policy.out", Produced.with(Serdes.String(), outcomeSerde));

		Properties props = new Properties();
		props.put(StreamsConfig.APPLICATION_ID_CONFIG, "reloadable-test");
		props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");

		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
			TestInputTopic<String, String> in = driver.createInputTopic("policy.in", Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic("policy.out",
					Serdes.String().deserializer(), outcomeSerde.deserializer());

			// Record 1 evaluated under v1
			in.pipeInput("k1", "{\"Amount\": 750}");
			TestRecord<String, DmnOutcomeEnvelope> r1 = out.readRecord();
			assertThat(r1.value().isOk()).isTrue();
			assertThat(r1.value().result()).isEqualTo("APPROVE_V1");
			assertThat(DmnOutcomeHeaders.readHeader(r1.headers(), DmnOutcomeHeaders.MODEL_DIGEST))
					.isEqualTo("sha256:v1-digest");
			assertThat(DmnOutcomeHeaders.readHeader(r1.headers(), DmnOutcomeHeaders.MODEL_VERSION)).isEqualTo("1.0.0");

			// Hot-swap atomically to v2 without restarting Kafka Streams
			reloadable.reload(v2);
			assertThat(reloadable.currentModelDigest()).isEqualTo("sha256:v2-digest");
			assertThat(reloadable.currentModelVersion()).isEqualTo("2.0.0");

			// Record 2 with identical payload evaluated under v2
			in.pipeInput("k2", "{\"Amount\": 750}");
			TestRecord<String, DmnOutcomeEnvelope> r2 = out.readRecord();
			assertThat(r2.value().isOk()).isTrue();
			assertThat(r2.value().result()).isEqualTo("REVIEW_V2");
			assertThat(DmnOutcomeHeaders.readHeader(r2.headers(), DmnOutcomeHeaders.MODEL_DIGEST))
					.isEqualTo("sha256:v2-digest");
			assertThat(DmnOutcomeHeaders.readHeader(r2.headers(), DmnOutcomeHeaders.MODEL_VERSION)).isEqualTo("2.0.0");
		}
	}

	@Test
	void executesSandboxedWasmBinaryInsideKafkaStreamsTopology() throws Exception {
		Path wasmPath = Path.of("..", "docs", "assets", "wasm", "small-traffic-violation.wasm");
		if (!Files.isRegularFile(wasmPath)) {
			wasmPath = Path.of("docs", "assets", "wasm", "small-traffic-violation.wasm");
		}
		assertThat(wasmPath).isRegularFile();

		DmnWasmEvaluator wasmEval = DmnWasmEvaluator.fromWasmPath(wasmPath, "Violation Points", "", "1.6.0-wasm");
		DmnReloadableEvaluator reloadable = DmnReloadableEvaluator.of(wasmEval.toEvaluator());

		Serde<DmnOutcomeEnvelope> outcomeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();
		StreamsBuilder builder = new StreamsBuilder();
		DmnKafkaStreamsTopology
				.enrichJson(builder.stream("wasm.in", Consumed.with(Serdes.String(), Serdes.String())), reloadable)
				.to("wasm.out", Produced.with(Serdes.String(), outcomeSerde));

		Properties props = new Properties();
		props.put(StreamsConfig.APPLICATION_ID_CONFIG, "wasm-ks-test");
		props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");

		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
			TestInputTopic<String, String> in = driver.createInputTopic("wasm.in", Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic("wasm.out",
					Serdes.String().deserializer(), outcomeSerde.deserializer());

			String severeViolation = "{\"Speed\": 140, \"SpeedLimit\": 100}";
			in.pipeInput("drv-1", severeViolation);

			TestRecord<String, DmnOutcomeEnvelope> rec = out.readRecord();
			assertThat(rec.value().isOk()).as("error=" + rec.value().error()).isTrue();
			assertThat(rec.value().result()).isEqualTo(BigDecimal.TEN);
			assertThat(DmnOutcomeHeaders.readHeader(rec.headers(), DmnOutcomeHeaders.OUTCOME_STATUS)).isEqualTo("OK");
			assertThat(DmnOutcomeHeaders.readHeader(rec.headers(), DmnOutcomeHeaders.MODEL_DIGEST))
					.startsWith("sha256:");
		}

		// Also verify multi-file nested-record payment routing WASM inside Kafka
		// Streams 4.x
		Path multiWasmPath = wasmPath.resolveSibling("multifile-payment-routing.wasm");
		assertThat(multiWasmPath).isRegularFile();
		DmnWasmEvaluator multiWasm = DmnWasmEvaluator.fromWasmPath(multiWasmPath, "*", "", "1.6.0-multifile-wasm");
		reloadable.reload(multiWasm.toEvaluator());

		try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
			TestInputTopic<String, String> in = driver.createInputTopic("wasm.in", Serdes.String().serializer(),
					Serdes.String().serializer());
			TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic("wasm.out",
					Serdes.String().deserializer(), outcomeSerde.deserializer());

			in.pipeInput("pay-1",
					"{\"Order\":{\"Amount\":12500.50,\"Currency\":\"EUR\",\"Country\":\"DE\",\"Segment\":\"CORPORATE\"}}");
			TestRecord<String, DmnOutcomeEnvelope> rec = out.readRecord();
			assertThat(rec.value().isOk()).as("error=" + rec.value().error()).isTrue();
			assertThat(rec.value().result()).isInstanceOf(Map.class);
			@SuppressWarnings("unchecked")
			Map<String, Object> outputs = (Map<String, Object>) rec.value().result();
			assertThat(outputs).containsKeys("RoutingChannel", "SettlementFee", "ValidOrder");
		}
	}

	@Test
	void enforcesLinuxOnlyScopeOrExecutesNativeSoWhenProvided() {
		String configuredSo = System.getProperty("dmn.ffm.test.so", "").trim();
		if (!DmnRustFfmEvaluator.isLinuxSupported()) {
			assertThatThrownBy(
					() -> DmnRustFfmEvaluator.load(Path.of("/nonexistent/libdmn.so"), "*", "sha256:test", "1.6.0"))
					.isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("Linux x86_64/aarch64");
			return;
		}
		if (configuredSo.isEmpty()) {
			assertThatThrownBy(
					() -> DmnRustFfmEvaluator.load(Path.of("/nonexistent/libdmn.so"), "*", "sha256:test", "1.6.0"))
					.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not found");
			return;
		}
		try (DmnRustFfmEvaluator ffm = DmnRustFfmEvaluator.load(Path.of(configuredSo), "Violation Points",
				"sha256:ffm-ci", "1.6.0-ffm")) {
			Serde<DmnOutcomeEnvelope> outcomeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();
			StreamsBuilder builder = new StreamsBuilder();
			DmnKafkaStreamsTopology
					.enrichJson(builder.stream("ffm.in", Consumed.with(Serdes.String(), Serdes.String())),
							ffm.toEvaluator())
					.to("ffm.out", Produced.with(Serdes.String(), outcomeSerde));

			Properties props = new Properties();
			props.put(StreamsConfig.APPLICATION_ID_CONFIG, "ffm-ks-linux-ci");
			props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");

			try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
				TestInputTopic<String, String> in = driver.createInputTopic("ffm.in", Serdes.String().serializer(),
						Serdes.String().serializer());
				TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic("ffm.out",
						Serdes.String().deserializer(), outcomeSerde.deserializer());

				in.pipeInput("drv-ffm-1", "{\"Speed\": 140, \"SpeedLimit\": 100}");
				TestRecord<String, DmnOutcomeEnvelope> rec = out.readRecord();
				assertThat(rec.value().isOk()).as("error=" + rec.value().error()).isTrue();
				assertThat(rec.value().result()).isEqualTo(BigDecimal.TEN);
				assertThat(DmnOutcomeHeaders.readHeader(rec.headers(), DmnOutcomeHeaders.OUTCOME_STATUS))
						.isEqualTo("OK");
				assertThat(DmnOutcomeHeaders.readHeader(rec.headers(), DmnOutcomeHeaders.MODEL_DIGEST))
						.isEqualTo("sha256:ffm-ci");
			}
		}
	}

	@Test
	void exercisesWasmResponseUnwrappingAndReloadableProcessorBuilder() {
		assertThatThrownBy(() -> DmnWasmEvaluator.fromWasmBytes(new byte[0], "*", "sha256:x", "1.0"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThat(DmnWasmEvaluator.unwrapWasmResponse("{\"ok\":true,\"outputs\":{\"A\":42}}", "*"))
				.isEqualTo(Map.of("A", BigDecimal.valueOf(42)));
		assertThat(DmnWasmEvaluator.unwrapWasmResponse("{\"ok\":true,\"outputs\":{\"A\":42}}", "A"))
				.isEqualTo(BigDecimal.valueOf(42));
		assertThatThrownBy(() -> DmnWasmEvaluator.unwrapWasmResponse("{\"ok\":true,\"outputs\":{\"A\":42}}", "B"))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not found");
		assertThatThrownBy(() -> DmnWasmEvaluator.unwrapWasmResponse("{\"ok\":false,\"error\":\"bad input\"}", "*"))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("bad input");

		DmnKafkaStreamsEvaluator eval = DmnKafkaStreamsEvaluator.forFunction("A", "sha256:r", "1.0", m -> "ok");
		DmnReloadableEvaluator rel = DmnReloadableEvaluator.of(eval);
		assertThat(DmnFixedKeyProcessorSupplier.<String>forLosslessJson(rel).build()).isNotNull();
		assertThat(DmnKafkaStreamsTopology.enrich(
				new StreamsBuilder().stream("t", Consumed.with(Serdes.String(), Serdes.String())), rel,
				DmnLosslessJsonSerde.jsonStringRecordCodec(), DmnTombstonePolicy.PASS_THROUGH_TOMBSTONE)).isNotNull();
	}
}
